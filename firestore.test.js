/**
 * ChatMe Firestore rules emulator tests.
 *
 * Run (needs JDK 11+ for the Firestore emulator):
 *   npm i -D firebase-tools @firebase/rules-unit-testing firebase
 *   npx firebase emulators:exec --only firestore \
 *     --project gen-lang-client-0377375691 "npx jest firestore.test.js"
 * (firebase.json points at the named database; the emulator uses the
 *  rules file from firebase.json. If your firebase-tools version wants
 *  a single-object firestore config for emulators, temporarily use
 *  {"firestore":{"rules":"firestore.rules"}} locally — do not commit.)
 *
 * Each fix: valid action passes, attack is denied.
 */
const fs = require('fs');
const {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails,
} = require('@firebase/rules-unit-testing');
const {
  doc, setDoc, updateDoc, deleteDoc, getDoc, getDocs, collection,
  writeBatch, serverTimestamp, Timestamp, query, where,
} = require('firebase/firestore');

let env;
const db = (uid) => env.authenticatedContext(uid).firestore();

async function seed(fn) {
  await env.withSecurityRulesDisabled(async (ctx) => fn(ctx.firestore()));
}

beforeAll(async () => {
  env = await initializeTestEnvironment({
    projectId: 'gen-lang-client-0377375691',
    firestore: { rules: fs.readFileSync('firestore.rules', 'utf8') },
  });
});
afterAll(async () => env.cleanup());
beforeEach(async () => env.clearFirestore());

const user = (uid, extra = {}) => ({
  uid, fullName: uid, userId: uid + '_handle', blockedUserIds: [],
  pinnedChatIds: [], archivedChatIds: [], ...extra,
});

// Fix 1: username change
test('1: owner frees old handle after profile moves; attack denied', async () => {
  await seed(async (d) => {
    await setDoc(doc(d, 'users/alice'), user('alice', { userId: 'new_handle' }));
    await setDoc(doc(d, 'usernames/old_handle'), { uid: 'alice', userId: 'old_handle' });
    await setDoc(doc(d, 'users/bob'), user('bob'));
    await setDoc(doc(d, 'usernames/bob_handle'), { uid: 'bob', userId: 'bob_handle' });
  });
  await assertSucceeds(deleteDoc(doc(db('alice'), 'usernames/old_handle')));
  // Still claimed by profile -> cannot delete own current handle.
  await seed(async (d) =>
    setDoc(doc(d, 'usernames/new_handle'), { uid: 'alice', userId: 'new_handle' }));
  await assertFails(deleteDoc(doc(db('alice'), 'usernames/new_handle')));
  // Someone else's handle.
  await assertFails(deleteDoc(doc(db('alice'), 'usernames/bob_handle')));
});

// Fix 2: profile sync on pending friend requests
test('2: sender/receiver sync own fields only, status unchanged', async () => {
  await seed(async (d) => setDoc(doc(d, 'friendRequests/alice_bob'), {
    requestId: 'alice_bob', senderId: 'alice', receiverId: 'bob',
    status: 'pending', senderName: 'A', receiverName: 'B',
  }));
  await assertSucceeds(updateDoc(doc(db('alice'), 'friendRequests/alice_bob'),
    { senderName: 'A2', senderProfileImage: 'x' }));
  await assertSucceeds(updateDoc(doc(db('bob'), 'friendRequests/alice_bob'),
    { receiverName: 'B2' }));
  await assertFails(updateDoc(doc(db('alice'), 'friendRequests/alice_bob'),
    { receiverName: 'hacked' }));
  await assertFails(updateDoc(doc(db('alice'), 'friendRequests/alice_bob'),
    { senderName: 'A3', status: 'accepted' }));
});

// Fix 3: seen marking cannot weaponise expiresAt
test('3: seen ok; past expiresAt / overwrite / seenBy forgery denied', async () => {
  await seed(async (d) => {
    await setDoc(doc(d, 'chats/alice_bob'),
      { chatId: 'alice_bob', participants: ['alice', 'bob'] });
    await setDoc(doc(d, 'chats/alice_bob/messages/m1'), {
      messageId: 'm1', chatId: 'alice_bob', senderId: 'alice',
      messageType: 'text', text: 'hi', seen: false, seenBy: [],
    });
    await setDoc(doc(d, 'chats/alice_bob/messages/m2'), {
      messageId: 'm2', chatId: 'alice_bob', senderId: 'alice',
      messageType: 'text', text: 'vanish', seen: false, seenBy: [],
      vanish: true,
    });
  });
  await assertSucceeds(updateDoc(doc(db('bob'), 'chats/alice_bob/messages/m1'),
    { seen: true, seenBy: ['bob'] }));
  await assertFails(updateDoc(doc(db('bob'), 'chats/alice_bob/messages/m1'),
    { seen: true, seenBy: ['bob'],
      expiresAt: Timestamp.fromMillis(Date.now() - 60000) }));
  await assertFails(updateDoc(doc(db('bob'), 'chats/alice_bob/messages/m1'),
    { seen: true, seenBy: ['bob', 'mallory'] }));
  // Vanish stamp near-future ok, far-future denied.
  await assertSucceeds(updateDoc(doc(db('bob'), 'chats/alice_bob/messages/m2'),
    { seen: true, seenBy: ['bob'],
      expiresAt: Timestamp.fromMillis(Date.now() + 30000) }));
  await assertFails(updateDoc(doc(db('bob'), 'chats/alice_bob/messages/m2'),
    { expiresAt: Timestamp.fromMillis(Date.now() + 86400000) }));
});

// Fix 4: friends only when request becomes accepted in same batch
test('4: accept batch creates friends; stale accepted cannot recreate', async () => {
  await seed(async (d) => setDoc(doc(d, 'friendRequests/alice_bob'), {
    requestId: 'alice_bob', senderId: 'alice', receiverId: 'bob', status: 'pending',
  }));
  const b = writeBatch(db('bob'));
  b.update(doc(db('bob'), 'friendRequests/alice_bob'), { status: 'accepted' });
  b.set(doc(db('bob'), 'friends/alice_bob'),
    { uid: 'alice', friendUid: 'bob', friendName: 'B' });
  b.set(doc(db('bob'), 'friends/bob_alice'),
    { uid: 'bob', friendUid: 'alice', friendName: 'A' });
  await assertSucceeds(b.commit());
  // Remove friend (docs deleted, request stays accepted), then attack:
  await seed(async (d) => {
    await deleteDoc(doc(d, 'friends/alice_bob'));
    await deleteDoc(doc(d, 'friends/bob_alice'));
  });
  await assertFails(setDoc(doc(db('alice'), 'friends/alice_bob'),
    { uid: 'alice', friendUid: 'bob' }));
});

// Fix 5: block enforced in rules
test('5: blocked sender cannot message or friend-request', async () => {
  await seed(async (d) => {
    await setDoc(doc(d, 'users/bob'), user('bob', { blockedUserIds: ['alice'] }));
    await setDoc(doc(d, 'users/alice'), user('alice'));
    await setDoc(doc(d, 'chats/alice_bob'),
      { chatId: 'alice_bob', participants: ['alice', 'bob'] });
  });
  await assertFails(setDoc(doc(db('alice'), 'chats/alice_bob/messages/x1'), {
    messageId: 'x1', chatId: 'alice_bob', senderId: 'alice',
    messageType: 'text', text: 'hi', timestamp: serverTimestamp(),
    seen: false, delivered: false, edited: false, deleted: false,
    reactions: {}, viewedBy: [], seenBy: [],
  }));
  await assertFails(setDoc(doc(db('alice'), 'friendRequests/alice_bob'), {
    requestId: 'alice_bob', senderId: 'alice', receiverId: 'bob', status: 'pending',
  }));
  // Bob (not blocked by alice) can still message.
  await assertSucceeds(setDoc(doc(db('bob'), 'chats/alice_bob/messages/x2'), {
    messageId: 'x2', chatId: 'alice_bob', senderId: 'bob',
    messageType: 'text', text: 'hi', timestamp: serverTimestamp(),
    seen: false, delivered: false, edited: false, deleted: false,
    reactions: {}, viewedBy: [], seenBy: [],
  }));
});

// Fix 6: private subdoc + friends-only statuses
test('6: private/data owner-only; statuses friends-only', async () => {
  await seed(async (d) => {
    await setDoc(doc(d, 'users/alice'), user('alice'));
    await setDoc(doc(d, 'users/alice/private/data'),
      { email: 'a@x', fcmToken: 't', backupFileId: 'f' });
    await setDoc(doc(d, 'friends/alice_bob'), { uid: 'alice', friendUid: 'bob' });
    const st = (uid) => ({ statusId: 's_' + uid, uid, text: 'hi',
      createdAt: Timestamp.now(),
      expiresAt: Timestamp.fromMillis(Date.now() + 3600000), seenBy: [uid] });
    await setDoc(doc(d, 'statuses/s_alice'), st('alice'));
    await setDoc(doc(d, 'statuses/s_carol'), st('carol'));
  });
  await assertSucceeds(getDoc(doc(db('alice'), 'users/alice/private/data')));
  await assertFails(getDoc(doc(db('bob'), 'users/alice/private/data')));
  await assertSucceeds(getDoc(doc(db('bob'), 'statuses/s_alice'))); // friend
  await assertFails(getDoc(doc(db('bob'), 'statuses/s_carol')));     // stranger
  await assertSucceeds(getDocs(query(collection(db('bob'), 'statuses'),
    where('uid', 'in', ['bob', 'alice']))));
});

// Fix 7: leaving member cannot promote others; handover works
test('7: leave cannot add admins; sole-admin handover ok', async () => {
  const grp = (admins) => ({ groupId: 'g1', groupName: 'G', createdBy: 'alice',
    members: ['alice', 'bob', 'carol'], memberCount: 3, adminIds: admins,
    pendingMembers: [], keyVersion: 1 });
  await seed(async (d) => setDoc(doc(d, 'groups/g1'), grp(['alice'])));
  // Bob (non-admin) leaves and tries to make carol admin.
  await assertFails(updateDoc(doc(db('bob'), 'groups/g1'), {
    members: ['alice', 'carol'], memberCount: 2, adminIds: ['alice', 'carol'],
  }));
  await assertSucceeds(updateDoc(doc(db('bob'), 'groups/g1'), {
    members: ['alice', 'carol'], memberCount: 2,
  }));
  // Sole admin alice leaves, hands over to bob.
  await seed(async (d) => setDoc(doc(d, 'groups/g1'), grp(['alice'])));
  await assertSucceeds(updateDoc(doc(db('alice'), 'groups/g1'), {
    members: ['bob', 'carol'], memberCount: 2, adminIds: ['bob'],
  }));
  // Sole admin leaves promoting two people -> denied.
  await seed(async (d) => setDoc(doc(d, 'groups/g1'), grp(['alice'])));
  await assertFails(updateDoc(doc(db('alice'), 'groups/g1'), {
    members: ['bob', 'carol'], memberCount: 2, adminIds: ['bob', 'carol'],
  }));
});

// Fix 8: removed member cannot rejoin until admin adds back
test('8: removed member rejoin denied; normal join ok', async () => {
  await seed(async (d) => setDoc(doc(d, 'groups/g1'), {
    groupId: 'g1', groupName: 'G', createdBy: 'alice',
    members: ['alice', 'bob'], memberCount: 2, adminIds: ['alice'],
    pendingMembers: [], keyVersion: 1, joinApprovalRequired: false,
    removedMembers: { mallory: { removedAt: 1, removedBy: 'alice' } },
  }));
  await assertFails(updateDoc(doc(db('mallory'), 'groups/g1'), {
    members: ['alice', 'bob', 'mallory'], memberCount: 3,
  }));
  await assertSucceeds(updateDoc(doc(db('carol'), 'groups/g1'), {
    members: ['alice', 'bob', 'carol'], memberCount: 3,
  }));
});

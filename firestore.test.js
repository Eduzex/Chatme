const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const CHARLIE_UID = "charlie_789";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user: cannot read users", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
});

test("User search: Authenticated user can query users and search by handle", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc(ALICE_UID).set({
      uid: ALICE_UID,
      fullName: "Alice Smith",
      email: "alice@example.com",
      userId: "spidychicha",
      isOnline: true,
      createdAt: new Date(),
      updatedAt: new Date(),
    });
    await context.firestore().collection("usernames").doc("spidychicha").set({
      userId: "spidychicha",
      uid: ALICE_UID,
      createdAt: new Date(),
    });
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertSucceeds(bobDb.collection("usernames").doc("spidychicha").get());
  await assertSucceeds(bobDb.collection("users").doc(ALICE_UID).get());
  await assertSucceeds(bobDb.collection("users").where("userId", "==", "spidychicha").get());
});

test("Friend request acceptance: Bob can create mutual friendship records for both Bob and Alice", async () => {
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Bob's own record: uid = Bob, friendUid = Alice
  await assertSucceeds(
    bobDb.collection("friends").doc(`${BOB_UID}_${ALICE_UID}`).set({
      uid: BOB_UID,
      friendUid: ALICE_UID,
      friendName: "Alice Smith",
      friendUserId: "alice_s",
      createdAt: new Date(),
    })
  );

  // Alice's record created by Bob on acceptance: uid = Alice, friendUid = Bob
  await assertSucceeds(
    bobDb.collection("friends").doc(`${ALICE_UID}_${BOB_UID}`).set({
      uid: ALICE_UID,
      friendUid: BOB_UID,
      friendName: "Bob Jones",
      friendUserId: "bob_j",
      createdAt: new Date(),
    })
  );
});

test("Group chat: Member can send message; non-member is rejected", async () => {
  const groupId = "group_fun";
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("groups").doc(groupId).set({
      groupId,
      groupName: "Study Group",
      createdBy: ALICE_UID,
      adminIds: [ALICE_UID],
      members: [ALICE_UID, BOB_UID],
      memberCount: 2,
      createdAt: new Date(),
      updatedAt: new Date(),
    });
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertSucceeds(
    bobDb.collection("groups").doc(groupId).collection("messages").doc("msg1").set({
      messageId: "msg1",
      groupId,
      senderId: BOB_UID,
      senderName: "Bob",
      text: "Hey everyone in study group!",
      timestamp: new Date(),
      seen: false,
      delivered: true,
    })
  );

  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  await assertFails(charlieDb.collection("groups").doc(groupId).get());
  await assertFails(
    charlieDb.collection("groups").doc(groupId).collection("messages").doc("msg2").set({
      messageId: "msg2",
      groupId,
      senderId: CHARLIE_UID,
      senderName: "Charlie",
      text: "I am crashing this group",
      timestamp: new Date(),
      seen: false,
      delivered: true,
    })
  );
});

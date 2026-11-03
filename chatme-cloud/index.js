require('dotenv').config();
const express = require('express');
const cors = require('cors');
const multer = require('multer');
const { createClient } = require('@supabase/supabase-js');
const admin = require('firebase-admin');
const { v4: uuidv4 } = require('uuid');
const mime = require('mime-types');
const path = require('path');
const fs = require('fs');

const app = express();
app.use(cors());
app.use(express.json());

// Initialize Firebase Admin
if (!admin.apps.length) {
    try {
        admin.initializeApp({
            credential: admin.credential.cert({
                projectId: process.env.FIREBASE_PROJECT_ID,
                clientEmail: process.env.FIREBASE_CLIENT_EMAIL,
                privateKey: process.env.FIREBASE_PRIVATE_KEY?.replace(/\\n/g, '\n'),
            })
        });
        console.log('Firebase Admin initialized');
    } catch (error) {
        console.error('Firebase Admin init failed:', error.message);
    }
}

// Initialize Supabase
const supabase = createClient(
    process.env.SUPABASE_URL,
    process.env.SUPABASE_SERVICE_ROLE_KEY
);

// Multer for file uploads (Memory storage for small files, Disk for large - here we use Disk for stability)
const upload = multer({ 
    dest: 'uploads/',
    limits: { fileSize: 100 * 1024 * 1024 } // 100MB Limit
});

// Middleware: Authenticate Firebase Token
const authenticate = async (req, res, next) => {
    const authHeader = req.headers.authorization;
    if (!authHeader || !authHeader.startsWith('Bearer ')) {
        return res.status(401).json({ success: false, error: 'Unauthorized: No token provided' });
    }

    const idToken = authHeader.split('Bearer ')[1];
    try {
        const decodedToken = await admin.auth().verifyIdToken(idToken);
        req.user = decodedToken;
        next();
    } catch (error) {
        console.error('Auth Error:', error.message);
        return res.status(401).json({ success: false, error: 'Unauthorized: Invalid token' });
    }
};

// GET / (Root)
app.get('/', (req, res) => {
    res.json({ message: 'ChatMe Cloud API is running', version: '1.0.0' });
});

// GET /api/v1/health
app.get('/api/v1/health', (req, res) => {
    res.json({ status: 'healthy', timestamp: new Date().toISOString() });
});

// POST /api/v1/upload (Single step upload)
app.post('/api/v1/upload', authenticate, upload.single('file'), async (req, res) => {
    console.log('Upload request received');
    if (!req.file) {
        console.error('No file in request');
        return res.status(400).json({ success: false, error: 'No file uploaded' });
    }

    const { path: tempPath, originalname, size, mimetype } = req.file;
    const fileId = `cm_${mimetype.startsWith('video') ? 'vid' : mimetype.startsWith('image') ? 'img' : 'doc'}_${uuidv4().split('-')[0]}`;
    const extension = path.extname(originalname);
    const storagePath = `${req.user.uid}/${fileId}${extension}`;

    try {
        const fileBuffer = fs.readFileSync(tempPath);
        console.log(`Uploading ${fileId} to Supabase...`);
        
        // 1. Upload to Supabase Storage
        const { data: storageData, error: storageError } = await supabase.storage
            .from('chatme-attachments')
            .upload(storagePath, fileBuffer, {
                contentType: mimetype,
                upsert: true
            });

        if (storageError) {
            console.error('Supabase Storage Error:', storageError.message);
            throw storageError;
        }

        // 2. Save metadata in DB
        const fileMetadata = {
            file_id: fileId,
            owner_id: req.user.uid,
            file_name: originalname,
            file_size: size,
            mime_type: mimetype,
            storage_path: storagePath,
            created_at: new Date()
        };

        const { error: dbError } = await supabase
            .from('files')
            .insert([fileMetadata]);

        if (dbError) {
            console.warn('DB Insert Error (non-fatal):', dbError.message);
        }
        
        if (fs.existsSync(tempPath)) fs.unlinkSync(tempPath); 

        const responseData = {
            success: true,
            fileId,
            fileName: originalname,
            fileSize: size,
            mimeType: mimetype,
            fileUrl: `${process.env.BASE_URL}/api/v1/files/${fileId}`,
            streamUrl: `${process.env.BASE_URL}/api/v1/stream/${fileId}`,
            downloadUrl: `${process.env.BASE_URL}/api/v1/download/${fileId}`,
            thumbnailUrl: `${process.env.BASE_URL}/api/v1/preview/${fileId}`
        };
        console.log('Upload success:', fileId);
        res.json(responseData);

    } catch (error) {
        console.error('Upload Process Error:', error.message);
        if (fs.existsSync(tempPath)) fs.unlinkSync(tempPath);
        res.status(500).json({ success: false, error: 'Upload failed: ' + error.message });
    }
});

// Multipart Upload Initiation (Stub)
app.post('/api/v1/upload/initiate', authenticate, async (req, res) => {
    const { fileName, mimeType, fileSize } = req.body;
    const uploadId = uuidv4();
    res.json({ success: true, uploadId, fileName, mimeType });
});

// Multipart Upload Completion (Stub)
app.post('/api/v1/upload/complete', authenticate, async (req, res) => {
    res.json({ success: true, message: 'Upload completed' });
});

// GET /api/v1/files/:fileId (Metadata)
app.get('/api/v1/files/:fileId', async (req, res) => {
    const { fileId } = req.params;
    try {
        const { data: file, error } = await supabase
            .from('files')
            .select('*')
            .eq('file_id', fileId)
            .single();

        if (error || !file) return res.status(404).json({ success: false, error: 'File not found' });
        
        res.json({
            success: true,
            fileId: file.file_id,
            fileName: file.file_name,
            fileSize: file.file_size,
            mimeType: file.mime_type,
            createdAt: file.created_at
        });
    } catch (error) {
        res.status(500).json({ success: false, error: error.message });
    }
});

// GET /api/v1/stream/:fileId (Video Streaming with Range support)
app.get('/api/v1/stream/:fileId', async (req, res) => {
    const { fileId } = req.params;

    try {
        const { data: file, error } = await supabase
            .from('files')
            .select('*')
            .eq('file_id', fileId)
            .single();

        if (!file) return res.status(404).send('File not found');

        const { data: blob, error: dlError } = await supabase.storage
            .from('chatme-attachments')
            .download(file.storage_path);

        if (dlError) throw dlError;

        const range = req.headers.range;
        const totalSize = blob.size;

        if (range) {
            const parts = range.replace(/bytes=/, "").split("-");
            const start = parseInt(parts[0], 10);
            const end = parts[1] ? parseInt(parts[1], 10) : totalSize - 1;
            const chunksize = (end - start) + 1;
            
            res.writeHead(206, {
                'Content-Range': `bytes ${start}-${end}/${totalSize}`,
                'Accept-Ranges': 'bytes',
                'Content-Length': chunksize,
                'Content-Type': file.mime_type,
            });
            
            const buffer = Buffer.from(await blob.arrayBuffer());
            res.end(buffer.slice(start, end + 1));
        } else {
            res.writeHead(200, {
                'Content-Length': totalSize,
                'Content-Type': file.mime_type,
            });
            const buffer = Buffer.from(await blob.arrayBuffer());
            res.end(buffer);
        }

    } catch (error) {
        console.error('Stream Error:', error.message);
        res.status(500).send('Streaming error');
    }
});

// GET /api/v1/download/:fileId
app.get('/api/v1/download/:fileId', async (req, res) => {
    const { fileId } = req.params;
    try {
        const { data: file } = await supabase.from('files').select('*').eq('file_id', fileId).single();
        if (!file) return res.status(404).send('Not found');

        const { data, error } = await supabase.storage.from('chatme-attachments').createSignedUrl(file.storage_path, 3600);
        if (error) throw error;
        res.redirect(data.signedUrl);
    } catch (error) {
        res.status(500).send('Download failed');
    }
});

// GET /api/v1/preview/:fileId
app.get('/api/v1/preview/:fileId', async (req, res) => {
    const { fileId } = req.params;
    try {
        const { data: file } = await supabase.from('files').select('*').eq('file_id', fileId).single();
        if (!file) return res.status(404).send('Not found');

        const { data, error } = await supabase.storage.from('chatme-attachments').createSignedUrl(file.storage_path, 60);
        if (error) throw error;
        res.redirect(data.signedUrl);
    } catch (error) {
        res.status(500).send('Preview failed');
    }
});

// POST /api/v1/notifications/send (Secure FCM delivery)
app.post('/api/v1/notifications/send', authenticate, async (req, res) => {
    const { targetUserId, targetUserIds, title, body, data } = req.body;

    const uids = targetUserIds || (targetUserId ? [targetUserId] : []);

    if (uids.length === 0) {
        return res.status(400).json({ success: false, error: 'targetUserId or targetUserIds is required' });
    }

    try {
        const results = [];
        
        // Process in chunks of 10 to avoid too many concurrent DB reads
        const chunks = [];
        for (let i = 0; i < uids.length; i += 10) {
            chunks.push(uids.slice(i, i + 10));
        }

        for (const chunk of chunks) {
            const userDocs = await Promise.all(
                chunk.map(uid => admin.firestore().collection('users').document(uid).get())
            );

            const messages = userDocs
                .map(doc => {
                    if (!doc.exists) return null;
                    const userData = doc.data();
                    const fcmToken = userData.fcmToken;
                    if (!fcmToken) return null;

                    return {
                        token: fcmToken,
                        notification: { title, body },
                        data: data || {},
                        android: {
                            priority: 'high',
                            notification: {
                                sound: 'default',
                                channelId: data?.channelId || 'chat_messages'
                            }
                        }
                    };
                })
                .filter(msg => msg !== null);

            if (messages.length > 0) {
                // Use sendEach for batch delivery
                const response = await admin.messaging().sendEach(messages);
                results.push(response);
            }
        }

        console.log(`FCM batch sent to ${uids.length} potential users`);
        res.json({ success: true, processed: uids.length });

    } catch (error) {
        console.error('FCM Batch Error:', error.message);
        res.status(500).json({ success: false, error: 'Notification delivery failed' });
    }
});

const PORT = process.env.PORT || 3000;
app.listen(PORT, '0.0.0.0', () => {
    console.log(`ChatMe Cloud Backend listening on 0.0.0.0:${PORT}`);
});

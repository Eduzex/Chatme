# ChatMe Cloud API Documentation (v1)

Base URL: `https://app-fijq9ap4p8n5.appmedo.com`

## Authentication
All write operations require a **Firebase ID Token** sent in the `Authorization` header.

Header: `Authorization: Bearer <FIREBASE_ID_TOKEN>`

---

## Endpoints

### 1. Root / Welcome
`GET /`
- **Response:** `{"message": "ChatMe Cloud API is running", "version": "1.0.0"}`

### 2. Health Check
`GET /api/v1/health`
- **Response:** `{"status": "healthy", "timestamp": "..."}`

### 3. Upload File (Standard)
`POST /api/v1/upload`
- **Auth Required:** Yes
- **Content-Type:** `multipart/form-data`
- **Body:**
  - `file`: Binary data (Max 100MB)
  - `category`: (Optional) `auto`, `image`, `video`, `audio`, `doc`
- **Response:**
```json
{
  "success": true,
  "fileId": "cm_vid_...",
  "fileName": "demo.mp4",
  "fileSize": 124556,
  "mimeType": "video/mp4",
  "fileUrl": "...",
  "streamUrl": "...",
  "downloadUrl": "...",
  "thumbnailUrl": "..."
}
```

### 4. Stream Media (Video/Audio)
`GET /api/v1/stream/:fileId`
- **Description:** Supports **HTTP Range Requests (206 Partial Content)**.
- **Headers:** `Range: bytes=start-end`

### 5. Download File
`GET /api/v1/download/:fileId`
- **Description:** Redirects to a signed URL for direct download.

### 6. Preview / Thumbnail
`GET /api/v1/preview/:fileId`
- **Description:** Redirects to a signed URL for viewing (shorter expiry).

### 7. File Details
`GET /api/v1/files/:fileId`
- **Response:** Metadata from database.

---

## Deployment Configuration (.env)
Required environment variables:
```env
PORT=3000
BASE_URL=https://app-fijq9ap4p8n5.appmedo.com
SUPABASE_URL=your_project_url
SUPABASE_SERVICE_ROLE_KEY=your_service_role_key
FIREBASE_PROJECT_ID=your_id
FIREBASE_CLIENT_EMAIL=your_email
FIREBASE_PRIVATE_KEY=your_key
```

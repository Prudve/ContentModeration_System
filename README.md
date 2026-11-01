# ConMod: Real-Time Multi-Tier Content Moderation System

A high-throughput, low-latency content moderation pipeline featuring real-time image OCR, text de-obfuscation, regex fast-path filtering, and deep transformer-based semantic classification (DistilRoBERTa + RoBERTa Sentiment Analysis) with a live moderator dashboard and WebSocket chat shell.

---

## Architecture Overview

```
                                [ Incoming Message / Image ]
                                              │
                                              ▼
                                 [ OCR Engine (EasyOCR) ]
                               (If image uploaded, extract text)
                                              │
                                              ▼
                             [ Stage 1: Text Normalizer ]
                       (De-obfuscates leetspeak, zero-width spaces,
                           repeated chars, hidden patterns)
                                              │
                                              ▼
                      ┌───────────────────────────────────────────────┐
                      │            Tier 1: Fast Path (Regex)          │
                      │  - Phishing & URL shorteners (bit.ly, etc.)   │
                      │  - Hard abuse / self-harm triggers            │
                      │  - High-confidence scam patterns              │
                      │  Latency: < 1 ms                              │
                      └───────────────────────┬───────────────────────┘
                                              │
                                              ├───────► Violation detected ──► [ BLOCK / REVIEW ]
                                              │
                                     Clean / Uncertain
                                              │
                                              ▼
                      ┌───────────────────────────────────────────────┐
                      │          Tier 2: Deep Semantic Path           │
                      │  - Fine-Tuned DistilRoBERTa Multi-Label Model │
                      │    (Toxic, Severe Toxic, Threat, Insult, etc.)│
                      │  - RoBERTa Sentiment Analysis                 │
                      │  Latency: ~15-30 ms (GPU) / ~80-120 ms (CPU)  │
                      └───────────────────────┬───────────────────────┘
                                              │
                                              ▼
                                   [ Calibrated Thresholds ]
                                              │
                       ┌──────────────────────┼──────────────────────┐
                       ▼                      ▼                      ▼
                 [ Allow: Clean ]      [ Review: Queue ]      [ Block: Drop ]
                 Broadcast to Chat     Sent to Moderator      Sender Notified
                                          Dashboard              Violation
```

---

## Repository Structure

```
conmod/
├── chat_app/                # Java OOP real-time chat & moderation platform
│   ├── src/com/conmod/chat/ # Domain models, services, auth, HTTP server, and pipeline client
│   ├── test/com/conmod/chat/# Comprehensive integration and unit test suite
│   ├── web/                 # Static web client (HTML, CSS, JS) and staff moderation console
│   ├── run.sh               # Cross-platform runner script (port 8080)
│   └── test.sh              # Test suite runner script
├── frontend/                # Standalone Python FastAPI demo web interface
│   ├── chat.html            # Real-time WebSocket chat client UI
│   └── dashboard.html       # Moderator human-in-the-loop review dashboard
├── model/                   # Machine learning models, FastAPI inference, data, training & eval
│   ├── app/                 # FastAPI server, multi-tier pipeline coordinator, and rules
│   │   ├── main.py          # FastAPI application entrypoint & WebSocket handlers
│   │   ├── pipeline.py      # Multi-tier moderation pipeline coordinator
│   │   ├── normalize.py     # De-obfuscation and text normalization
│   │   ├── ocr.py           # Optical Character Recognition (EasyOCR)
│   │   ├── ocr_enhanced.py  # Advanced multi-pass OCR
│   │   ├── phishing_layout.py # Visual layout analysis for phishing detection
│   │   ├── image_classifier.py # Image moderation classification connector
│   │   ├── tier1.py         # Fast-path regex rules (< 1ms)
│   │   └── tier2.py         # Deep semantic classification (DistilRoBERTa)
│   ├── image_model/         # MobileNetV3 image classifier
│   │   ├── checkpoints/     # Trained model weights (image_model.pt)
│   │   ├── data_v3/         # Image dataset (local testing/training, gitignored)
│   │   ├── evaluate.py      # Image evaluation & confusion matrix
│   │   ├── predict.py       # Image classification inference module
│   │   └── train.py         # MobileNetV3 transfer learning trainer
│   ├── eval/                # Evaluation & benchmark suite
│   │   ├── benchmark_pipeline.py # Full pipeline benchmark
│   │   ├── benchmark_fusion.py   # Text + image fusion benchmark
│   │   ├── benchmark_ocr.py      # OCR comparative benchmark
│   │   ├── build_dataset.py      # Dataset builder
│   │   ├── evaluate.py           # Benchmark runner
│   │   └── generate_data.py      # Test data generator
│   └── training/            # Baseline & fine-tuning Jupyter notebooks
│       ├── baseline.ipynb
│       └── finetuning.ipynb
├── requirements.txt         # Python project dependencies
├── .gitattributes           # Git LFS tracking rules
├── .gitignore               # Repository ignore rules (excludes local datasets, build artifacts)
└── README.md                # Project documentation and architecture guide
```

---

## Windows Setup Guide (Step-by-Step)

Follow these instructions to set up and run the environment on **Windows 10 / 11 (64-bit)**.

### 1. Prerequisites

Before starting, ensure the following are installed on your Windows machine:

1. **Python 3.10 or 3.11 (64-bit)**
   - Download from [python.org](https://www.python.org/downloads/windows/).
   - ⚠️ **Important during installation**: Check the box **"Add python.exe to PATH"**.
   - *Note*: Avoid Python 3.13+ for now, as several compiled machine learning wheels (PyTorch, EasyOCR, Shapely) do not yet have stable Windows wheels on 3.13+.
2. **Git for Windows**
   - Download from [git-scm.com](https://git-scm.com/download/win).
   - If tracking model weights via Git LFS, ensure the **Git LFS** component is checked.
3. **Microsoft Visual C++ 2015–2022 Redistributable (x64)**
   - Required by PyTorch, OpenCV, and scientific Python packages on Windows.
   - Download and run the installer: [Direct Microsoft Download](https://aka.ms/vs/17/release/vc_redist.x64.exe).
4. **NVIDIA GPU & Drivers (Optional, but recommended for speed)**
   - If you have an NVIDIA GPU (RTX 30/40 series, GTX 1660, etc.), ensure you have the latest drivers from [nvidia.com/drivers](https://www.nvidia.com/Download/index.aspx).
   - The setup instructions below configure PyTorch with CUDA 12.1.
   - If you don't have an NVIDIA GPU, the project will automatically fall back to CPU mode.

---

### 2. Clone the Repository

Open your terminal (**PowerShell** or **Command Prompt**) and clone the repository:

```cmd
git clone <YOUR_REPO_URL>
cd conmod
```

---

### 3. Windows PowerShell Script Execution Policy

If using **PowerShell**, Windows blocks executing local scripts by default. If you see:
> `File ...\Activate.ps1 cannot be loaded because running scripts is disabled on this system.`

Run this command once in your PowerShell session to allow virtual environment activation:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
```

*(If you use standard Command Prompt `cmd.exe`, you do not need this step).*

---

### 4. Create and Activate Virtual Environment

Create an isolated virtual environment named `venv`:

#### Using PowerShell:
```powershell
python -m venv venv
.\venv\Scripts\Activate.ps1
```

#### Using Command Prompt (cmd.exe):
```cmd
python -m venv venv
venv\Scripts\activate.bat
```

Once activated, your command line prompt will start with `(venv)`.

Upgrade `pip` to the latest version:
```cmd
python -m pip install --upgrade pip
```

---

### 5. Install Dependencies

Choose **Option A** if you have an NVIDIA GPU, or **Option B** for CPU-only:

#### Option A: With NVIDIA GPU Acceleration (CUDA 12.1) — Recommended
Install PyTorch + TorchVision with CUDA 12.1 support, then install the remaining project packages:

```cmd
pip install torch torchvision --index-url https://download.pytorch.org/whl/cu121
pip install -r requirements.txt
```

#### Option B: CPU-Only (Laptops or PCs without NVIDIA GPU)
If you do not have an NVIDIA GPU, install the lightweight CPU wheels:

```cmd
pip install torch torchvision --index-url https://download.pytorch.org/whl/cpu
pip install -r requirements.txt
```

---

### 6. Model Weights Setup (`model/`)

The Tier 2 classifier relies on fine-tuned weights located in `model/model.safetensors` (~314 MB).

#### If the repository uses Git Large File Storage (Git LFS):
Run this in the repository root to pull the model weights:
```cmd
git lfs install
git lfs pull
```

#### If model weights are shared via team drive:
1. Ensure the following files exist in `model/`:
   - `config.json`
   - `model.safetensors` *(Must be in this directory)*
   - `tokenizer.json`
   - `tokenizer_config.json`
   - `vocab.json`
   - `merges.txt`
   - `special_tokens_map.json`
2. If `model.safetensors` is missing, download it from your team's drive/storage link and place it directly into the `model/` directory.

#### Automatic Model Downloads on First Run:
- **EasyOCR**: On the first image upload or OCR call, EasyOCR will automatically download CRAFT and recognition weights to `C:\Users\<YourUser>\.EasyOCR\model\`.
- **Sentiment Model**: The sentiment analyzer pipeline will download `cardiffnlp/twitter-roberta-base-sentiment-latest` into `C:\Users\<YourUser>\.cache\huggingface\hub\`.

---

### 7. Verification Smoke Test

Run the quick verification script to confirm text normalization and imports are working:

```cmd
python test.py
```
**Expected output**:
```
phree iphone
```

Verify GPU/CUDA availability in your active virtual environment:
```cmd
python -c "import torch; print('PyTorch Version:', torch.__version__); print('CUDA Available:', torch.cuda.is_available()); print('Device Name:', torch.cuda.get_device_name(0) if torch.cuda.is_available() else 'CPU')"
```

---

## Running the Application

Start the FastAPI application with live auto-reload enabled:

```cmd
uvicorn model.app.main:app --reload --host 127.0.0.1 --port 8000
```

*(Or from the `model/` directory: `cd model && uvicorn app.main:app --reload`)*

Once started, open your browser and navigate to:

| Interface | URL | Description |
| :--- | :--- | :--- |
| **Real-Time Chat App UI** | [http://localhost:8080/](http://localhost:8080/) | Full-featured real-time chat platform in Java (OOP). Features live text & image posting, AutoMod threshold enforcement, audit logs, and test presets. |
| **Moderated Chat** | [http://127.0.0.1:8000/](http://127.0.0.1:8000/) | Live chat shell. Messages are moderated in real time. Supports image uploads for OCR analysis. |
| **Moderator Dashboard** | [http://127.0.0.1:8000/dashboard](http://127.0.0.1:8000/dashboard) | Human-in-the-loop queue. Review, approve, or reject flagged borderline messages. |
| **Interactive API Docs** | [http://127.0.0.1:8000/docs](http://127.0.0.1:8000/docs) | Swagger UI for exploring and testing API endpoints. |
| **Alternative API Docs** | [http://127.0.0.1:8000/redoc](http://127.0.0.1:8000/redoc) | ReDoc interface for API specifications. |

---

### Running the Java Chat Platform

The chat application is implemented in **Java 24** using Object-Oriented Programming (OOP) with domain models, strategy patterns, a thread-safe in-memory message store, and real-time SSE streaming.

#### Quick Start:
Run using the provided shell script:
```bash
./chat_app/run.sh
```
Or compile and run directly with standard Java:
```bash
mkdir -p chat_app/bin
javac -encoding UTF-8 -d chat_app/bin $(find chat_app/src -name "*.java")
java -cp chat_app/bin com.conmod.chat.Main 8080
```

Once running, navigate to **[http://localhost:8080/](http://localhost:8080/)**.
- **No login required**: Customize your display name and avatar color directly from the bottom-left user panel.
- **Channel Switching**: Navigate seamlessly between `#general`, `#ai-discussion`, `#memes-and-media`, and `#🛡️-moderation-logs`.
- **Media Pass-Through**: Attach and post images freely (unmoderated pass-through policy) with instant thumbnail preview and full-size image viewer.
- **AutoMod Drop**: Messages meeting or exceeding the reject threshold are blocked from posting, an in-line AutoMod alert is shown only to the sender, and an audit incident is logged to `#🛡️-moderation-logs`.
- **Review Holding**: Messages falling into the review threshold range are held and routed directly to the **Moderator Review Queue** for admin inspection via the JavaFX Desktop Application.
- **Quick Test Presets**: Below the chat input, click quick preset pills to immediately test Clean, Review, Insult Block, Threat Block, Toxic Block, Phishing Fast-Path, or Attach Sample Image.

---

## Data Flow Architecture: End-to-End Chat & Moderator Review Pipeline

The ConMod platform coordinates an end-to-end multi-tier pipeline connecting the web-based chat messaging client, the Java OOP backend server, the deep learning classification model, and the standalone **JavaFX Moderator Desktop Application** downloaded by administrators.

### 1. Architectural Diagram

```
┌────────────────────────────────────────────────────────────────────────────────────────────────────────┐
│                                       CHAT APP CLIENT (WEB BROWSER)                                     │
│  - Real-time text and media messaging                                                                  │
│  - Dynamic channel switching (#general, #ai-discussion, #memes-and-media, #🛡️-moderation-logs)         │
│  - No login required (custom display name & avatar color)                                              │
│  - Clyde-style AutoMod blocked alert cards & review pending holding notices                            │
└───────────────────────────────────┬───────────────────────────────────▲────────────────────────────────┘
                                    │ HTTP POST /api/channels/messages  │ SSE Stream /api/events
                                    │ (content, author, attachment)     │ (message_created, review_resolved)
                                    ▼                                   │
┌───────────────────────────────────────────────────────────────────────┴────────────────────────────────┐
│                                 JAVA CHAT SERVER (com.conmod.chat.Main)                          │
│                                                                                                        │
│  ┌───────────────────────────────┐        ┌─────────────────────────┐        ┌───────────────────────┐ │
│  │      ChatHttpServer        │        │     MessageService      │        │ ModerationQueueService│ │
│  │  - REST & SSE Handlers        │───────►│  - Workflow coordinator │───────►│  - In-memory holding  │ │
│  │  - Lightweight HTTP Server    │        │  - Decision enforcement│        │  - Status tracking    │ │
│  └───────────────────────────────┘        └───────────┬─────────────┘        └───────────────────────┘ │
└───────────────────────────────────────────────────────┼────────────────────────────────────────────────┘
                                                        │
                                                        ▼
                            ┌───────────────────────────────────────────────────────┐
                            │      IModerationService (Composite Strategy)          │
                            │  Primary:  Python FastAPI ML Pipeline (/api/moderate) │
                            │  Fallback: LocalRuleEngineFallback (Zero downtime)    │
                            └───────────────────────────┬───────────────────────────┘
                                                        │
                                                        ▼
                            ┌───────────────────────────────────────────────────────┐
                            │         Calibrated Multi-Tier Policy Decision         │
                            │  Category      | Accept  | Review       | Reject      │
                            │  Toxic         | < 0.50  | 0.50 - 0.989 | >= 0.990    │
                            │  Threat        | < 0.50  | 0.50 - 0.949 | >= 0.950    │
                            │  Insult        | < 0.50  | 0.50 - 0.943 | >= 0.944    │
                            │  Identity Hate | < 0.50  | 0.50 - 0.949 | >= 0.950    │
                            └───────┬───────────────────┬───────────────────┬───────┘
                                    │                   │                   │
                  [ ACCEPT (< 0.50) ]                   │                   [ REJECT (>= Block Threshold) ]
                                    │                   │                   │
                                    ▼                   │                   ▼
                     Post to Channel (#general)         │            Drop Message Permanently
                     Broadcast via SSE to Clients       │            Sender gets Clyde-Style Alert
                                                        │            Log incident to #🛡️-moderation-logs
                                                        ▼
                                           [ REVIEW (0.50 <= score < Block) ]
                                                        │
                                                        ├─────────────────────────────────────────┐
                                                        ▼                                         ▼
                                        Hold in ModerationQueueService               Notify Sender:
                                        Status: PENDING_REVIEW                       "Held for Moderator Review"
                                        Broadcast SSE event: "review_queued"
                                                        │
                                                        ▼
┌────────────────────────────────────────────────────────────────────────────────────────────────────────┐
│                              JAVAFX MODERATOR DESKTOP APPLICATION (ADMIN)                              │
│                                                                                                        │
│  - Downloaded and run natively by Administrators / Moderators on Windows / macOS / Linux               │
│  - Connects to http://localhost:8080/api/events (SSE) to receive real-time review items               │
│  - Modern Sleek Dark Theme UI with split-pane layout:                                                │
│      * Left: Real-time Pending Review Queue Table with severity badges & timestamps                    │
│      * Right Top: Deep AI Score Breakdown Card (Toxic, Threat, Insult, Hate meters)                   │
│      * Right Bottom: Action Toolbar: [ ✅ APPROVE (A) ]  [ 🛑 REJECT (R) ]  [ ⚠️ WARN USER ]           │
│  - Submits decisions to http://localhost:8080/api/moderation/review                                    │
└───────────────────────────────────┬────────────────────────────────────────────────────────────────────┘
                                    │
                                    │ HTTP POST /api/moderation/review
                                    │ { "reviewId": "...", "action": "APPROVE" | "REJECT", "note": "..." }
                                    ▼
       ┌───────────────────────────────────────────────────────────────────────────┐
       │                               DECISION OUTCOME                            │
       │                                                                           │
       │  If APPROVED:                                                             │
       │    1. Message status updated to APPROVED.                                 │
       │    2. Message posted to target chat channel (#general).                │
       │    3. Broadcasted via SSE (message_created) to all chat web clients.   │
       │    4. Logged to #🛡️-moderation-logs: "✅ [Moderator Approved] By Admin"    │
       │    5. SSE event "review_resolved" emitted to Desktop App.                 │
       │                                                                           │
       │  If REJECTED:                                                             │
       │    1. Message status updated to REJECTED (permanently discarded).         │
       │    2. Logged to #🛡️-moderation-logs: "🛑 [Moderator Rejected] By Admin"    │
       │    3. SSE event "review_resolved" emitted to Desktop App.                 │
       └───────────────────────────────────────────────────────────────────────────┘
```

---

### 2. Backend Endpoints for the JavaFX Desktop Application

The Java Chat Platform exposes dedicated, lightweight REST and SSE streaming endpoints specifically designed for the JavaFX Desktop Moderator client:

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/moderation/queue?status=PENDING` | Returns JSON list of all pending messages awaiting moderator review. Also supports `?status=ALL` or `?status=RESOLVED`. |
| `POST` | `/api/moderation/review` | Actions a review item (`APPROVE` or `REJECT`) with optional moderator notes. |
| `GET` | `/api/moderation/stats` | Returns real-time metrics: scanned, allowed, flagged, blocked, pending review count, and approved/rejected counts. |
| `GET` | `/api/thresholds` | Returns the calibrated moderation matrix thresholds and active image pass-through policies. |
| `GET` | `/api/channels/messages?channelId=ch-logs` | Fetches historical moderation audit logs. |
| `GET` | `/api/events` | Server-Sent Events (SSE) stream broadcasting `review_queued`, `review_resolved`, and `message_created` events in real time. |

#### Example: Review Queue Item Payload (`GET /api/moderation/queue`)
```json
{
  "count": 1,
  "pendingCount": 1,
  "approvedCount": 2,
  "rejectedCount": 1,
  "items": [
    {
      "id": "rev-932a7f81",
      "channelId": "ch-general",
      "channelName": "general",
      "submittedAt": 1793015480000,
      "formattedSubmittedAt": "2026-10-26 17:35:20",
      "status": "PENDING",
      "reviewedAt": 0,
      "reviewedBy": null,
      "reviewNote": null,
      "message": {
        "id": "msg-932a7f81",
        "channelId": "ch-general",
        "content": "Shut up you annoying fool, get out of here.",
        "timestamp": 1793015480000,
        "formattedTime": "05:35 pm",
        "status": "PENDING_REVIEW",
        "author": {
          "id": "user-borderline",
          "username": "BorderlineUser",
          "avatarColor": "#FEE75C"
        }
      },
      "verdict": {
        "status": "REVIEW",
        "displayName": "Moderator Review",
        "latencyMs": 2,
        "tier": "fallback_engine",
        "violationDetails": "Insult: 0.7250 in [0.50, 0.9440) (Review Threshold)",
        "scores": {
          "toxic": 0.025,
          "threat": 0.015,
          "insult": 0.725,
          "identity_hate": 0.012
        }
      }
    }
  ]
}
```

#### Example: Submit Review Action (`POST /api/moderation/review`)
**Request**:
```json
{
  "reviewId": "rev-932a7f81",
  "action": "APPROVE",
  "moderator": "Admin_Alex",
  "note": "Acceptable in current context"
}
```
**Response**:
```json
{
  "success": true,
  "action": "APPROVE",
  "item": {
    "id": "rev-932a7f81",
    "status": "APPROVED",
    "reviewedAt": 1793015500000,
    "reviewedBy": "Admin_Alex",
    "reviewNote": "Acceptable in current context"
  }
}
```

---

## Prompt for Building the JavaFX Moderator Desktop Application

Below is the complete, comprehensive specification prompt that can be provided to an AI developer or software engineering team to construct the standalone **JavaFX Moderator Desktop Application**:

````markdown
# PROMPT: JavaFX Content Moderation Desktop Application (ConMod Admin Cockpit)

You are an expert Java Desktop Architect specializing in JavaFX 21+, reactive asynchronous architecture, and professional UI/UX design.

### Objective
Create a standalone, native desktop application in JavaFX named **ConMod Admin Cockpit**. The application will be downloaded and executed by platform administrators to monitor, inspect, and moderate flagged chat messages in real-time.

### Target Backend
The desktop app connects to the ConMod Java Messaging Platform running at:
`http://localhost:8080` (Configurable in application settings).

### Technology Stack
- **Language**: Java 21+ / Java 24
- **UI Framework**: JavaFX 21+ (ControlsFX, Ikonli FontAwesome/Feather icons)
- **Networking**: Java Standard `java.net.http.HttpClient` with reactive streaming support for Server-Sent Events (SSE)
- **JSON Parser**: `com.google.code.gson` or `com.fasterxml.jackson.core`
- **Build Tool**: Gradle (`build.gradle`) or Maven (`pom.xml`)

---

### Core Functional Requirements

1. **Real-Time Live Review Queue**:
   - Establish a persistent SSE connection to `http://localhost:8080/api/events`.
   - Listen for `review_queued` and `review_resolved` events to dynamically update the queue without manual polling.
   - Fallback automatic polling mechanism (`GET /api/moderation/queue?status=PENDING`) every 5 seconds if SSE connection drops, with auto-reconnect.

2. **Split-Pane Master-Detail Cockpit Layout**:
   - **Top Dashboard Metrics Bar**:
     * Counter cards: `Pending Review` (Amber badge), `Total Approved` (Green), `Total Rejected` (Red), `AutoMod Dropped` (Dark Red), and `Backend Status` (Live indicator).
   - **Left Pane (Master Queue Table)**:
     * TableView with columns: `Severity Indicator`, `Channel`, `Author`, `Message Snippet`, `Top Violation Score`, `Timestamp`.
     * Quick filter buttons: `All Pending`, `High Toxicity`, `Threats`, `Insults`, `Identity Hate`.
     * Live search field to filter by username or content keywords.
   - **Right Pane (Detail & Inspection Card)**:
     * Full message preview card displaying author avatar, username, timestamp, and target channel.
     * If an image attachment exists, render the thumbnail with zoom lightbox modal.
     * **Multi-Label AI Score Meters**:
       - Horizontal visual progress bars for each category:
         * **Toxic**: Score [0.0 - 1.0], Accept < 0.50, Review [0.50, 0.990), Reject >= 0.990
         * **Threat**: Score [0.0 - 1.0], Accept < 0.50, Review [0.50, 0.950), Reject >= 0.950
         * **Insult**: Score [0.0 - 1.0], Accept < 0.50, Review [0.50, 0.944), Reject >= 0.944
         * **Identity Hate**: Score [0.0 - 1.0], Accept < 0.50, Review [0.50, 0.950), Reject >= 0.950
       - Color coding: Green (< 0.50), Amber ([0.50, Threshold)), Red (>= Threshold).
       - Inference latency and evaluated pipeline tier badge (`DistilRoBERTa Tier 2` or `Fast-Path Tier 1`).
   - **Bottom Action Bar**:
     * `✅ Approve Message (HotKey: Enter or 'A')`:
       Sends `POST /api/moderation/review` with `action="APPROVE"`. Publishes message to the chat channel.
     * `🛑 Reject / Drop (HotKey: Delete or 'R')`:
       Sends `POST /api/moderation/review` with `action="REJECT"`. Drops message and logs audit event.
     * `⚠️ Warn User`:
       Logs an administrative warning.
     * Optional moderator note text box before submitting action.

3. **Audio & Desktop Notification Alerts**:
   - Play a subtle notification chime when a new message enters the review queue.
   - Windows system tray notification: `"[ConMod Alert] New message held for review from @User in #general"`.

4. **Visual Aesthetics (Modern Dark Theme)**:
   - Window background: `#313338` (Chat App primary)
   - Left Sidebar: `#2B2D31` (Chat App secondary)
   - Header & Cards: `#1E1F22` (Chat App darker)
   - Accent Blurple: `#5865F2`
   - Success Green: `#57F287`
   - Danger Red: `#ED4245`
   - Warning Amber: `#FEE75C`
   - Modern typography: `Noto Sans`, `Segoe UI`, or system clean sans-serif.

---

### Step-by-Step Implementation Guide & Project Structure

#### Directory Layout:
```
conmod-desktop-javafx/
├── build.gradle (or pom.xml)
├── src/main/java/com/conmod/desktop/
│   ├── MainApp.java                   # JavaFX Application entrypoint
│   ├── controller/
│   │   ├── MainController.java        # Dashboard & split-pane view controller
│   │   └── SettingsController.java    # Server URL & notification settings
│   ├── model/
│   │   ├── ReviewItemDto.java         # Data model matching backend JSON
│   │   ├── MessageDto.java            # Message metadata & author
│   │   ├── ModerationVerdictDto.java  # Category scores & reasons
│   │   └── SystemStatsDto.java        # Counter metrics
│   ├── service/
│   │   ├── ModerationApiClient.java   # HttpClient for REST calls
│   │   ├── SseEventListener.java      # SSE background listener thread
│   │   └── AudioNotificationService.java
│   └── util/
│       └── Formatters.java
└── src/main/resources/
    ├── fxml/
    │   ├── main_view.fxml
    │   └── settings_dialog.fxml
    ├── css/
    │   └── chat_theme.css
    └── sounds/
        └── alert.wav
```

#### Minimal `pom.xml` Dependencies:
```xml
<dependencies>
    <dependency>
        <groupId>org.openjfx</groupId>
        <artifactId>javafx-controls</artifactId>
        <version>21.0.2</version>
    </dependency>
    <dependency>
        <groupId>org.openjfx</groupId>
        <artifactId>javafx-fxml</artifactId>
        <version>21.0.2</version>
    </dependency>
    <dependency>
        <groupId>org.controlsfx</groupId>
        <artifactId>controlsfx</artifactId>
        <version>11.2.0</version>
    </dependency>
    <dependency>
        <groupId>com.google.code.gson</groupId>
        <artifactId>gson</artifactId>
        <version>2.10.1</version>
    </dependency>
</dependencies>
```

#### Core Service Example (`ModerationApiClient.java`):
```java
package com.conmod.desktop.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

public class ModerationApiClient {
    private final String baseUrl;
    private final HttpClient httpClient;
    private final Gson gson = new Gson();

    public ModerationApiClient(String baseUrl) {
        this.baseUrl = baseUrl;
        this.httpClient = HttpClient.newHttpClient();
    }

    public void approveReview(String reviewId, String moderator, String note) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("reviewId", reviewId);
        body.addProperty("action", "APPROVE");
        body.addProperty("moderator", moderator);
        body.addProperty("note", note);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/moderation/review"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    public void rejectReview(String reviewId, String moderator, String note) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("reviewId", reviewId);
        body.addProperty("action", "REJECT");
        body.addProperty("moderator", moderator);
        body.addProperty("note", note);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/moderation/review"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
```

Implement the above JavaFX application completely to establish full operational synergy with the ConMod Java Chat Platform.
````

---


## Evaluating the Pipeline

To run latency benchmarks, routing efficiency analysis, and stage 1 normalization ablation tests:

```cmd
cd model/eval
python evaluate.py
cd ../..
```

This runs evaluation across synthetic chat messages and outputs:
- **Routing Efficiency**: Percentage of messages resolved at Tier 1 (< 1ms) vs Tier 2.
- **Latency Metrics**: Median and p95 latencies for regex vs transformer inference.
- **Ablation Study**: Detection improvement introduced by the text de-obfuscation normalizer.

---

## Windows Troubleshooting & FAQ

### Q1: `PSSecurityException` when running `.\venv\Scripts\Activate.ps1`
**Solution**: Run PowerShell and execute:
```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
```
Then run `.\venv\Scripts\Activate.ps1` again. Alternatively, switch to Command Prompt (`cmd.exe`) and run `venv\Scripts\activate.bat`.

---

### Q2: `ImportError: DLL load failed while importing ...` or `torch` won't load
**Cause**: Missing Visual C++ Runtime libraries on Windows.  
**Solution**: Download and install [VC++ 2015–2022 Redistributable (x64)](https://aka.ms/vs/17/release/vc_redist.x64.exe), then restart your terminal.

---

### Q3: `CUDA out of memory` or CUDA device errors
**Solution**:
1. ConMod is optimized to run on GPUs with 4GB+ VRAM or on CPU.
2. In `app/tier2.py`, hardware detection is automated:
   ```python
   device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
   ```
3. If your GPU memory is constrained by other applications, you can force CPU execution by setting the environment variable in your terminal:
   - In PowerShell: `$env:CUDA_VISIBLE_DEVICES=""`
   - In Command Prompt: `set CUDA_VISIBLE_DEVICES=`

---

### Q4: Port 8000 already in use
**Solution**: Start Uvicorn on another port:
```cmd
uvicorn app.main:app --reload --host 127.0.0.1 --port 8080
```
Then navigate to `http://127.0.0.1:8080/`.

---

### Q5: Git "Filename too long" error on Windows
**Solution**: Enable Windows long paths in Git:
```cmd
git config --system core.longpaths true
```

---

## Team Contribution Guidelines

1. **Do NOT commit virtual environments**: Ensure `venv/` or `.venv/` is never pushed.
2. **Do NOT commit checkpoints**: Checkpoints in `training/results/` contain large optimizer states (>600MB each) and are ignored by `.gitignore`.
3. **Model Weights**: If modifying the model architecture or weights, use Git LFS or update the team drive link.
4. **Formatting**: Keep code compliant with standard PEP 8 styling.

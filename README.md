# ConMod: Real-Time Multi-Tier Content Moderation & Messaging Platform

A high-throughput, low-latency content moderation ecosystem combining an NLP machine learning pipeline (DistilRoBERTa semantic classification, multi-pass EasyOCR-to-text inference, and text de-obfuscation) with dynamic context profiles (Academic, Standard, Friendly), an enterprise Java Object-Oriented Moderation Gateway, real-time web messaging platform, and staff review portal.

---

## System Architecture

```
                                 [ Incoming Message / Image Attachment ]
                                                    │
                                                    ▼
                     ┌─────────────────────────────────────────────────────────────┐
                     │              Java OOP Moderation Gateway                    │
                     │  - ContentFactory: Polymorphic TextContent & ImageContent   │
                     │  - Bounded ThreadPoolExecutor (10-20 threads, queue: 250)   │
                     │  - CircuitBreaker (CLOSED ──> OPEN ──> HALF_OPEN)           │
                     └──────────────────────────────┬──────────────────────────────┘
                                                    │
                                                    ▼
                     ┌─────────────────────────────────────────────────────────────┐
                     │          Chain of Responsibility (Moderation Rules)         │
                     │  1. FastPathRule: Hot-reloading regex & URL filters (<1ms)  │
                     │  2. ToxicityRule: DistilRoBERTa semantic score thresholds   │
                     │  3. ImageOCRRule: High-fidelity OCR-to-Text neural pipeline │
                     │  4. DynamicContextRule: Multi-profile threshold calibration │
                     └──────────────────────────────┬──────────────────────────────┘
                                                    │
                                                    ▼
                     ┌─────────────────────────────────────────────────────────────┐
                     │           Score Aggregation Strategy (Strategy Pattern)     │
                     │  - MaxScoreStrategy: Peak category severity                 │
                     │  - WeightedScoreStrategy: Calibrated category weights       │
                     │  - RuleBasedStrategy: Strict hierarchical precedence        │
                     └──────────────────────────────┬──────────────────────────────┘
                                                    │
                                                    ▼
                                         [ Final Calibrated Verdict ]
                                                    │
                         ┌──────────────────────────┼──────────────────────────┐
                         ▼                          ▼                          ▼
                 [ Allow / Deliver ]       [ Hold for Review ]         [ Block / Drop ]
                 Broadcast via SSE to      Held in Staff Queue;        Sender notified of
                 chat channel clients      Subject of Observers        violation; logged
```

---

## Quick Start (One-Click Master Runner)

A single master runner script starts both the Python ML inference service and the Java Chat Platform concurrently. It features:
- **Smart Virtual Environment Detection**: Automatically detects your active venv, checks `./venv`, `./.venv`, or `./env`, and creates one if missing—without hardcoding any machine paths.
- **Dependency Caching**: Verifies installed packages before attempting download. If dependencies are already installed, it skips downloading to save time and bandwidth.
- **Service Links Banner**: Displays direct clickable URLs and pre-seeded login credentials right in your terminal.
- **Graceful Termination**: Automatically shuts down background processes when you press `Ctrl+C`.

### Windows (Recommended First)

#### Using Windows Command Prompt (`cmd.exe`):
```cmd
start.bat
```

#### Using Windows PowerShell:
```powershell
.\start.ps1
```

*(If PowerShell script execution is restricted on Windows, run once: `Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass`)*

---

### macOS / Linux

```bash
chmod +x start.sh chat_app/run.sh chat_app/test.sh
./start.sh
```

---

### Live Application Endpoints

Once started, navigate to any of the following URLs in your web browser:

| Interface | URL | Access / Role | Description |
| :--- | :--- | :--- | :--- |
| **Login Portal** | [http://localhost:8080/login.html](http://localhost:8080/login.html) | All | Role-based authentication, lockout protection, and password management. |
| **Chat Application** | [http://localhost:8080/](http://localhost:8080/) | Users, Mods, Admins | Real-time chat, channels, image uploads, preset pills, and live message status. |
| **Staff Moderation Portal** | [http://localhost:8080/staff.html](http://localhost:8080/staff.html) | Moderators & Admins | Review queue, audit trail, user reports, appeals, hot-reload regexes, config. |
| **FastAPI Swagger Docs** | [http://127.0.0.1:8000/docs](http://127.0.0.1:8000/docs) | All | Interactive OpenAPI / Swagger API documentation. |
| **FastAPI ReDoc Docs** | [http://127.0.0.1:8000/redoc](http://127.0.0.1:8000/redoc) | All | Alternative clean API documentation interface. |

#### Pre-Seeded Demonstration Accounts

| Username | Password | Role | Permissions |
| :--- | :--- | :--- | :--- |
| `alice` | `UserPass123!` | `User` | Send messages, upload images, report messages, submit appeals |
| `bob` | `UserPass123!` | `User` | Send messages, upload images, report messages, submit appeals |
| `mod_alex` | `StaffPass123!` | `Moderator` | Staff portal access, resolve review items, adjudicate user reports |
| `mod_sam` | `StaffPass123!` | `Moderator` | Staff portal access, resolve review items, adjudicate user reports |
| `admin` | `AdminPass123!` | `Admin` | Full access: resolve escalated reviews, appeals, hot-reload rules, export |

---

## Detailed Setup & Manual Execution

### 1. Prerequisites

- **Python**: Version `3.10` or `3.11` (64-bit) — *Ensure "Add python.exe to PATH" is checked during Windows installation.*
- **Java**: JDK `17` or higher (`Java 21` or `Java 24` recommended).
- **Git**: For version control.
- *(Optional)* **NVIDIA GPU** with CUDA 12.1+ for hardware-accelerated transformer and vision inference (CPU mode is automatically selected if no GPU is found).

---

### 2. Manual Environment Configuration

#### Windows (Command Prompt / PowerShell):
```cmd
:: Create and activate virtual environment
python -m venv venv
call venv\Scripts\activate.bat

:: Upgrade pip
python -m pip install --upgrade pip

:: For NVIDIA GPU (CUDA 12.1):
pip install torch torchvision --index-url https://download.pytorch.org/whl/cu121
:: OR for CPU-Only:
pip install torch torchvision --index-url https://download.pytorch.org/whl/cpu

:: Install required dependencies
pip install -r requirements.txt
```

#### macOS / Linux:
```bash
# Create and activate virtual environment
python3 -m venv venv
source venv/bin/activate

# Upgrade pip
python -m pip install --upgrade pip

# For NVIDIA GPU (Linux):
pip install torch torchvision --index-url https://download.pytorch.org/whl/cu121
# OR for CPU-Only / Apple Silicon (MPS):
pip install torch torchvision
pip install -r requirements.txt
```

---

### 3. Running Services Manually

#### Python ML Inference Server (Port 8000):
- **Windows**:
  ```cmd
  python -m uvicorn app.main:app --app-dir model --host 127.0.0.1 --port 8000 --reload
  ```
- **macOS / Linux**:
  ```bash
  uvicorn app.main:app --app-dir model --host 127.0.0.1 --port 8000 --reload
  ```

#### Java Chat Platform (Port 8080):
- **Windows**:
  ```cmd
  chat_app\run.bat
  ```
- **macOS / Linux**:
  ```bash
  ./chat_app/run.sh
  ```

---

## Testing & Quality Assurance

The repository includes a comprehensive 35-test unit and integration test suite:

### Windows:
```cmd
chat_app\test.bat
```

### macOS / Linux:
```bash
./chat_app/test.sh
```

### Test Suite Breakdown:
- **`ChatPlatformTest` (24 Tests)**:
  - Role-based login and PBKDF2 hash verification
  - 3-failure 5-minute security lockout and automatic unlocking
  - Role authorization boundary enforcement (Users blocked from staff console)
  - Message delivery lifecycle (`Delivered`, `Pending Review`, `Blocked`)
  - Image size, MIME type, and upload owner validation
  - Mute restrictions and rate-limiting enforcement
  - Staff approve / reject workflows and idempotency
  - User reporting constraints (no self-reporting, deduplication)
  - Single-use appeal lifecycle (`Submitted` → `Under Review` → `Upheld`/`Overturned`)
  - Conflict-of-interest prevention (original moderator cannot adjudicate penalty appeal)
  - Delivery state machine illegal transition rejection
- **`ModerationGatewayTest` (11 Tests)**:
  - `ContentFactory` polymorphic creation and metadata validation
  - `FastPathRule` scam blocking and shortener flagging
  - Atomic hot-reloading of regex patterns via rule chain
  - Strategy pattern score aggregations (`Max`, `Weighted`, `RuleBased`)
  - Circuit breaker failure tripping, timeout recovery, and safe review queue holding
  - Singleton thread-pool concurrency handling (≥ 10 simultaneous concurrent requests without dropping)

---

## Architectural Deep Dive

### 1. Robust OOP Moderation Gateway (Java)
- **Domain Content Model & Factory Pattern**: Polymorphic `Content` hierarchy (`TextContent`, `ImageContent`) constructed via `ContentFactory` with metadata validation and MIME verification.
- **Chain of Responsibility**: Pluggable, ordered `ModerationRule` chain (`FastPathRule`, `ToxicityRule`, `ImageClassRule`, `PhishingRule`, `MemeHarassmentRule`) with short-circuit evaluation.
- **Dynamic Hot-Reloading**: Administrator `/api/staff/rules` endpoint allowing real-time injection and atomic updating of scam regex patterns without service restarts.
- **Strategy Pattern Score Aggregation**: Dynamic evaluation strategies (`MaxScoreStrategy`, `WeightedScoreStrategy`, `RuleBasedStrategy`) configurable live via staff endpoints.
- **Circuit Breaker Pattern**: Three-state circuit breaker (`CLOSED`, `OPEN`, `HALF_OPEN`) with threshold tripping (trips after 3 consecutive failures). Safe failover policy: unscanned items during ML outages are safely held in the moderator review queue rather than being dropped or blindly approved.
- **Observer Pattern**: Asynchronous `ModerationObserver` publishing event records to `FeedbackLogObserver`, accumulating human review actions into `chat_app/data/feedback_retrain.jsonl` for continuous model re-training.
- **Adapter Pattern**: `PythonInferenceAdapter` seamlessly translating Java domain content objects to FastAPI inference payloads and adapting score structures.
- **High Concurrency & Bounded Thread Pool**: Thread-safe `ModerationGateway` backed by a bounded `ThreadPoolExecutor` (10 core, 20 max threads, 250 capacity queue), verified to handle concurrent burst traffic without dropping requests.

### 2. Multi-Modal Machine Learning Pipeline (Python FastAPI)
- **Text De-Obfuscation & Normalization**: Strips leetspeak substitutions, zero-width characters, repeated characters, and phonetic evasions before classification.
- **Tier 1 Fast Path**: Sub-millisecond compiled regex rules targeting URL shorteners, financial scams, credentials harvesting, and severe threat patterns.
- **Tier 2 Deep Semantic Classification**: Fine-tuned DistilRoBERTa multi-label classification (`toxic`, `severe_toxic`, `threat`, `insult`, `identity_hate`) paired with RoBERTa sentiment analysis.
- **OCR-to-Text Visual Moderation**: Pure EasyOCR text extraction passed directly through the multi-tier RoBERTa text pipeline, eliminating low-data computer vision misclassifications while accurately filtering visual memes, text overlays, and screenshot abuse.
- **Dynamic Context Profiles**: Dynamic threshold tuning across three distinct environments (Academic, Standard, Friendly) adjustable live from UI switches or REST API.
- **Automated Device Selection**: Intelligent acceleration fallback (`CUDA GPU` → `Apple Silicon MPS` → `Multi-core CPU`).
- **Explanatory Indicators**: Returns influential violation tokens and explanatory rationale to help human moderators make fast, informed decisions.

---

## Dynamic Moderation Context Profiles

ConMod dynamically adjusts category thresholds based on the active conversation context:

### 1. 🎓 Academic (Strict)
*Zero-tolerance environment for academic, professional, and institutional discourse.*
- **Toxic**: Accept `< 0.35` | Review `0.35 - 0.85` | Block `≥ 0.85`
- **Threat / Insult / Identity Hate**: Accept `< 0.30` | Review `0.30 - 0.80` | Block `≥ 0.80`

### 2. 🛡️ Standard (Balanced)
*Default community baseline balancing open expression with strong protection against severe harm.*
- **Toxic**: Accept `< 0.50` | Review `0.50 - 0.990` | Block `≥ 0.990`
- **Threat / Identity Hate**: Accept `< 0.50` | Review `0.50 - 0.950` | Block `≥ 0.950`
- **Insult**: Accept `< 0.50` | Review `0.50 - 0.944` | Block `≥ 0.944`

### 3. ☕ Friendly (Relaxed)
*Casual community environment permitting informal banter, gaming slang, and heated debate while firmly blocking severe harms.*
- **Toxic**: Accept `< 0.70` | Review `0.70 - 0.998` | Block `≥ 0.998`
- **Threat / Insult**: Accept `< 0.65` | Review `0.65 - 0.980` | Block `≥ 0.980`
- **Identity Hate**: Accept `< 0.60` | Review `0.60 - 0.970` | Block `≥ 0.970`

---

## Staff Admin API Endpoints

The Java Chat Platform provides dedicated administrative REST endpoints:

| Endpoint | Method | Role | Description |
| :--- | :---: | :---: | :--- |
| `/api/moderation/queue` | `GET` | Mod / Admin | Retrieves pending, approved, or rejected review items. |
| `/api/moderation/review` | `POST` | Mod / Admin | Submits an action (`APPROVE` or `REJECT`) with optional moderator notes. |
| `/api/staff/reports` | `GET` / `POST` | Mod / Admin | Retrieves user-reported cases and records moderator resolution. |
| `/api/staff/appeals` | `GET` / `POST` | Mod / Admin | Retrieves user appeals and adjudicates (`UPHELD` or `OVERTURNED`). |
| `/api/staff/rules` | `GET` / `POST` | Admin | Views and dynamically hot-reloads regex moderation rules at runtime. |
| `/api/staff/config` | `GET` / `POST` | Admin | Updates score aggregation strategy, rule flags, and thread pool settings. |
| `/api/staff/evaluation` | `GET` | Admin | Calculates batch evaluation metrics (Accuracy, Precision, Recall, F1). |
| `/api/staff/evaluation/export` | `GET` | Admin | Exports full moderation evaluation report as a downloadable CSV. |
| `/api/staff/restrictions` | `POST` | Mod / Admin | Applies or lifts user mute penalties and message rate limits. |
| `/api/staff/audit` | `GET` | Mod / Admin | Retrieves complete chronological system audit events. |

---

## Repository Structure

```
ContentModeration_System/
├── start.bat                # Windows Command Prompt one-click startup runner
├── start.ps1                # Windows PowerShell startup runner
├── start.sh                 # Linux / macOS startup runner
├── requirements.txt         # Python ML pipeline dependencies
├── .gitignore               # Strict exclusion of build binaries, checkpoints, datasets
├── README.md                # Project documentation and architectural manual
├── chat_app/                # Java Real-Time Chat & OOP Moderation Platform
│   ├── run.bat              # Windows chat runner script
│   ├── run.sh               # Linux / macOS chat runner script
│   ├── test.bat             # Windows 35-test unit & integration runner
│   ├── test.sh              # Linux / macOS test runner
│   ├── src/com/conmod/chat/
│   │   ├── Main.java        # Platform entrypoint
│   │   ├── auth/            # Role-based login, password hashing, and lockout
│   │   ├── messaging/       # Messaging services, moderation coordinators, channels
│   │   ├── model/           # Domain models: Message, User, Verdict, ReviewItem
│   │   ├── moderation/      # OOP Moderation Gateway & Design Patterns:
│   │   │   ├── Content.java                # Domain model & ContentFactory
│   │   │   ├── ModerationRule.java         # Chain of Responsibility & hot-reload rules
│   │   │   ├── ScoreAggregator.java        # Strategy Pattern score aggregation
│   │   │   ├── CircuitBreaker.java         # Resilient 3-state Circuit Breaker
│   │   │   ├── ModerationObserver.java     # Observer Pattern & feedback logging
│   │   │   ├── PythonInferenceAdapter.java # Adapter Pattern for Python ML service
│   │   │   ├── ModerationGateway.java      # Singleton Gateway & bounded thread pool
│   │   │   ├── CompositeModerationService.java # Moderation orchestrator
│   │   │   └── LocalRuleEngineFallback.java    # Zero-downtime offline rule fallback
│   │   ├── server/          # HTTP & SSE streaming server (ChatHttpServer)
│   │   ├── service/         # MessageService, GuildManager, EventBroadcaster
│   │   └── util/            # WebHelpers, JSON parser, and security utilities
│   ├── test/com/conmod/chat/
│   │   ├── messaging/       # ChatPlatformTest (24 platform integration tests)
│   │   └── moderation/      # ModerationGatewayTest (11 OOP Gateway tests)
│   └── web/                 # Web interfaces
│       ├── index.html       # Real-time chat web interface
│       ├── login.html       # Role-based login and password management
│       ├── staff.html       # Moderator & Admin review cockpit
│       ├── css/             # Chat and staff styling
│       └── js/              # SSE event listeners, chat logic, staff dashboard
└── model/                   # Python FastAPI & Machine Learning Pipeline
    ├── app/
    │   ├── main.py          # FastAPI application & REST endpoints
    │   ├── pipeline.py      # Multi-tier pipeline coordinator
    │   ├── tier1.py         # Fast-path regex engine (< 1ms)
    │   ├── tier2.py         # DistilRoBERTa semantic inference
    │   ├── image_classifier.py # MobileNetV3 image inference connector
    │   ├── phishing_layout.py  # Visual contour and phishing layout analyzer
    │   ├── ocr.py           # Optical Character Recognition (EasyOCR)
    │   ├── ocr_enhanced.py  # Multi-pass OCR pre-processor
    │   └── normalize.py     # Text de-obfuscation normalizer
    ├── image_model/         # MobileNetV3 Image Model Training & Inference
    │   ├── predict.py       # Standalone image inference module
    │   ├── train.py         # Transfer learning trainer
    │   ├── evaluate.py      # Confusion matrix and precision/recall evaluation
    │   └── checkpoints/     # Trained weights (image_model.pt, gitignored)
    ├── eval/                # Benchmarking & Verification Suite
    │   ├── benchmark_pipeline.py # End-to-end pipeline latency benchmark
    │   ├── benchmark_fusion.py   # Multi-modal fusion comparison
    │   ├── benchmark_ocr.py      # OCR comparative benchmark
    │   └── evaluate.py           # Evaluation runner
    └── training/            # Jupyter training notebooks (baseline & fine-tuning)
```

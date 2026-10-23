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
├── frontend/
│   ├── chat.html            # Real-time WebSocket chat client UI
│   └── dashboard.html       # Moderator human-in-the-loop review dashboard
├── model/                   # Everything model, backend, data, training & eval
│   ├── app/                 # FastAPI server, pipeline coordinator, and rules
│   │   ├── main.py
│   │   ├── pipeline.py
│   │   ├── normalize.py
│   │   ├── ocr.py
│   │   ├── tier1.py
│   │   └── tier2.py
│   ├── data/                # Benchmark & training datasets
│   │   ├── test_chat.csv
│   │   ├── test_chat_full.csv
│   │   └── train.csv
│   ├── eval/                # Evaluation & benchmark suite
│   │   ├── evaluate.py
│   │   └── generate_data.py
│   ├── training/            # Baseline & fine-tuning notebooks
│   │   ├── baseline.ipynb
│   │   └── finetuning.ipynb
│   ├── config.json          # DistilRoBERTa model configuration
│   ├── model.safetensors    # Fine-tuned model weights (~314MB)
│   ├── tokenizer.json       # Fast tokenizer
│   ├── tokenizer_config.json
│   ├── vocab.json
│   ├── merges.txt
│   ├── special_tokens_map.json
│   └── test.py              # Test script inside model
├── requirements.txt         # Project dependencies
├── test.py                  # Quick smoke test script
├── .gitattributes           # Git LFS tracking rules
├── .gitignore               # Repository ignore rules
└── README.md                # This setup guide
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
| **Moderated Chat** | [http://127.0.0.1:8000/](http://127.0.0.1:8000/) | Live chat shell. Messages are moderated in real time. Supports image uploads for OCR analysis. |
| **Moderator Dashboard** | [http://127.0.0.1:8000/dashboard](http://127.0.0.1:8000/dashboard) | Human-in-the-loop queue. Review, approve, or reject flagged borderline messages. |
| **Interactive API Docs** | [http://127.0.0.1:8000/docs](http://127.0.0.1:8000/docs) | Swagger UI for exploring and testing API endpoints. |
| **Alternative API Docs** | [http://127.0.0.1:8000/redoc](http://127.0.0.1:8000/redoc) | ReDoc interface for API specifications. |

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

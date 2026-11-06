# ==============================================================================
# ConMod - Content Moderation Platform Multi-Stage Production Dockerfile
# Combines Python FastAPI Neural Inference Engine + Java Chat Platform
# ==============================================================================

# Stage 1: Compile Java Chat Platform
FROM eclipse-temurin:21-jdk-jammy AS java-builder
WORKDIR /app
COPY chat_app/src ./chat_app/src
RUN mkdir -p chat_app/bin && \
    javac -encoding UTF-8 -d chat_app/bin $(find chat_app/src -name "*.java")

# Stage 2: Production Unified Runtime (Python 3.11 + OpenJDK 21)
FROM python:3.11-slim-bookworm

# Install OpenJDK 21, curl, and native runtime libraries
RUN apt-get update && apt-get install -y --no-install-recommends \
    openjdk-21-jre-headless \
    curl \
    libgl1-mesa-glx \
    libglib2.0-0 \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# Install Python ML dependencies
COPY requirements.txt ./requirements.txt
RUN pip install --no-cache-dir --upgrade pip && \
    pip install --no-cache-dir torch --index-url https://download.pytorch.org/whl/cpu && \
    pip install --no-cache-dir -r requirements.txt

# Copy Model, Application Code, and Web Assets
COPY model ./model
COPY chat_app/web ./chat_app/web
COPY --from=java-builder /app/chat_app/bin ./chat_app/bin

# Create directories for runtime accounts, logs, and uploads
RUN mkdir -p chat_app/data chat_app/uploads

# Expose Java Platform Port
EXPOSE 8080

# Environment defaults
ENV PYTHON_MODEL_ENDPOINT=http://127.0.0.1:8000/api/moderate/text
ENV JAVA_PORT=8080

# Startup script launching Python ML backend & Java Platform Gateway
RUN echo '#!/bin/bash\n\
echo "Starting Python FastAPI Moderation Service on port 8000..."\n\
python -m uvicorn app.main:app --app-dir model --host 127.0.0.1 --port 8000 &\n\
PYTHON_PID=$!\n\
\n\
echo "Waiting for Python ML model to initialize..."\n\
for i in {1..30}; do\n\
  if curl -s http://127.0.0.1:8000/docs > /dev/null; then\n\
    echo "Python FastAPI inference ready!"\n\
    break\n\
  fi\n\
  sleep 1\n\
done\n\
\n\
echo "Starting ConMod Java Chat Platform on port ${PORT:-8080}..."\n\
exec java -Dfile.encoding=UTF-8 -cp chat_app/bin com.conmod.chat.Main ${PORT:-8080}\n\
' > /app/entrypoint.sh && chmod +x /app/entrypoint.sh

ENTRYPOINT ["/app/entrypoint.sh"]


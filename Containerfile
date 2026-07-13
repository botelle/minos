# minos PR-proxy (rootless podman on iris).
# Build: podman build -t minos -f Containerfile .
FROM docker.io/library/python:3.13-slim
WORKDIR /app
RUN pip install --no-cache-dir fastapi 'uvicorn[standard]' 'httpx[http2]' python-multipart 'pyjwt[crypto]'
COPY app.py .
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8790"]

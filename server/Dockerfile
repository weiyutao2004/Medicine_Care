FROM python:3.12-slim
WORKDIR /app
COPY relay.py .
ENV PYTHONDONTWRITEBYTECODE=1
CMD ["python", "relay.py", "--bind", "0.0.0.0", "--data", "/data", "--publish-code-file", "/run/secrets/medicine_publish_code"]

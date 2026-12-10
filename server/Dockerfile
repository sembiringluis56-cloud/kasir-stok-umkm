FROM python:3.12-slim
WORKDIR /app
COPY server.py initial.json ./
ENV PYTHONUNBUFFERED=1 KASIR_DB=/data/kasir.sqlite3 PORT=8080
EXPOSE 8080
VOLUME ["/data"]
CMD ["python","server.py"]

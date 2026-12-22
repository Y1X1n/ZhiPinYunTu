ARG PYTHON_IMAGE=docker.m.daocloud.io/library/python:3.13-slim
FROM ${PYTHON_IMAGE}

WORKDIR /app
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 PIP_NO_CACHE_DIR=1 APP_ENV=prod

ARG PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple
COPY requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir -i ${PIP_INDEX_URL} -r /app/requirements.txt

COPY app /app/app
COPY models /app/models

EXPOSE 8200
CMD ["python", "-m", "uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8200"]

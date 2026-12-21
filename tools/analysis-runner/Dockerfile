FROM doctor-assistant/sandbox-python:3.12
USER root
RUN pip install --no-cache-dir numpy==2.2.6 pandas==2.2.3 openpyxl==3.1.5 defusedxml==0.7.1 \
 && mkdir -p /workspace/input /workspace/analysis /workspace/work /workspace/output
COPY runner.py /opt/runner.py
WORKDIR /workspace
USER 1000:1000
ENTRYPOINT ["python", "-I", "-B", "/opt/runner.py", "prepare"]

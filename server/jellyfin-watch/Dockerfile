FROM alpine:3.23
RUN apk add --no-cache git python3 ca-certificates
COPY watch.py judge.py test_watch.py /app/
RUN cd /app && PYTHONDONTWRITEBYTECODE=1 python3 -m unittest -q test_watch && rm test_watch.py
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
VOLUME /state
# It has written its state in the last day.
HEALTHCHECK --interval=30m --start-period=30m CMD [ -n "$(find /state/state.json -mmin -1440)" ]
CMD ["python3", "/app/watch.py"]

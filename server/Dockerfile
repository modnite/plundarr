ARG BASE=jellyfin/jellyfin:latest
FROM golang:1.27-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY *.go ./
COPY web ./web
COPY testdata ./testdata
ARG VERSION=dev
RUN go vet ./... && go test ./... && CGO_ENABLED=0 go build -trimpath -ldflags "-s -w -X main.version=${VERSION}" -o /plundarr-server .

# An ffmpeg that can compare two pictures the way people see them (VMAF). Jellyfin's can't.
FROM alpine:3.23 AS score
RUN apk add --no-cache curl tar xz && cd /tmp && from=https://github.com/BtbN/FFmpeg-Builds/releases/download/latest && file=ffmpeg-n9.1-latest-linux64-gpl-9.1.tar.xz \
 && curl -fsSLO $from/$file && curl -fsSL $from/checksums.sha256 | grep " $file\$" | sha256sum -c && tar xf $file --strip-components=1 && mv bin/ffmpeg /score-ffmpeg

# Makes old films smaller on the graphics chip. Only built when it is asked for: docker build --target compressor
# BASE is any image with Jellyfin's ffmpeg, so the one you have already takes no extra space.
FROM ${BASE} AS compressor
COPY --from=score /score-ffmpeg /usr/local/bin/score-ffmpeg
COPY --from=build /plundarr-server /plundarr-server
EXPOSE 7576
USER 0
# Jellyfin itself doesn't run here.
HEALTHCHECK NONE
ENTRYPOINT ["/plundarr-server", "compressor"]
CMD []

FROM scratch
# To check who is at the other end of a secure connection, such as a Usenet server.
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /plundarr-server /plundarr-server
EXPOSE 7575
VOLUME /config
HEALTHCHECK --interval=30s --timeout=5s CMD ["/plundarr-server", "healthcheck"]
ENTRYPOINT ["/plundarr-server"]

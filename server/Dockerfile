FROM golang:1.27-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY *.go ./
COPY web ./web
COPY testdata ./testdata
ARG VERSION=dev
RUN go vet ./... && go test ./... && CGO_ENABLED=0 go build -trimpath -ldflags "-s -w -X main.version=${VERSION}" -o /plundarr-server .

FROM scratch
# To check who is at the other end of a secure connection, such as a Usenet server.
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /plundarr-server /plundarr-server
EXPOSE 7575
VOLUME /config
HEALTHCHECK --interval=30s --timeout=5s CMD ["/plundarr-server", "healthcheck"]
ENTRYPOINT ["/plundarr-server"]

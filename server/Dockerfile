# syntax=docker/dockerfile:1.7

FROM golang:1.26-alpine AS builder
WORKDIR /src

RUN apk add --no-cache ca-certificates git

COPY go.mod go.sum ./
RUN go mod download

COPY . .
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/wisp-server ./cmd/wisp-server

FROM alpine:3.21
RUN apk add --no-cache ca-certificates wget tzdata \
    && adduser -D -u 10001 wisp

USER wisp
WORKDIR /home/wisp
COPY --from=builder /out/wisp-server /usr/local/bin/wisp-server

EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/healthz >/dev/null 2>&1 || exit 1

ENTRYPOINT ["/usr/local/bin/wisp-server"]

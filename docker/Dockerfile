FROM rust:1.97-slim-bookworm AS builder
RUN apt-get update && apt-get install -y --no-install-recommends git ca-certificates \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /work
ENV CARGO_NET_GIT_FETCH_WITH_CLI=true
COPY server/Cargo.toml server/Cargo.lock ./
COPY server/src ./src
RUN cargo build --locked --release

FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=builder /work/target/release/tv-asr-server /usr/local/bin/tv-asr-server
USER 65532:65532
EXPOSE 18080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD curl -fsS http://127.0.0.1:18080/healthz || exit 1
ENTRYPOINT ["/usr/local/bin/tv-asr-server"]

// Plundarr Server: one address and one sign-in in front of unmodified Radarr, Sonarr, Prowlarr and Jellyfin.
package main

import (
	"context"
	"errors"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"
	_ "time/tzdata"
)

var version = "dev"

func env(name, fallback string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return fallback
}

func configDir() string { return env("PLUNDARR_CONFIG", "/config") }

func main() {
	addr := env("PLUNDARR_LISTEN", ":7575")
	if len(os.Args) > 1 && os.Args[1] == "healthcheck" {
		c := http.Client{Timeout: 4 * time.Second}
		r, err := c.Get("http://127.0.0.1" + addr + "/healthz")
		if err != nil || r.StatusCode != 200 {
			os.Exit(1)
		}
		return
	}
	if len(os.Args) > 1 && os.Args[1] == "compressor" {
		runCompressor()
		return
	}
	store, err := OpenStore(filepath.Join(configDir(), "plundarr.json"))
	if err != nil {
		log.Fatalf("error: can't open the settings file: %v", err)
	}
	srv, err := NewServer(store, EnginesFromEnv())
	if err != nil {
		log.Fatal("error: ", err)
	}
	h := &http.Server{Addr: addr, Handler: squeeze(srv), ReadHeaderTimeout: 15 * time.Second, IdleTimeout: 2 * time.Minute}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go srv.backupLoop(ctx)
	go srv.arrivingLoop(ctx)
	go srv.newsLoop(ctx)
	go srv.sentLoop(ctx, "radarr")
	go srv.sentLoop(ctx, "sonarr")
	go srv.shareLoop(ctx)
	go srv.watchLoop(ctx)
	go srv.timesLoop(ctx)
	go srv.compressLoop(ctx)
	go srv.catalogLoop(ctx)
	go srv.refusalsLoop(ctx)
	go srv.aboutLoop(ctx)
	for _, id := range []string{"radarr", "sonarr"} {
		if e := srv.engine(id); e != nil {
			go srv.importLoop(ctx, e)
			go srv.libraryLoop(ctx, e)
			go srv.stuckLoop(ctx, e)
		}
	}
	go srv.feedsLoop(ctx, env("PLUNDARR_FEEDS", ""))
	go func() {
		<-ctx.Done()
		c, cancel := context.WithTimeout(context.Background(), 8*time.Second)
		defer cancel()
		h.Shutdown(c)
	}()
	log.Printf("Plundarr Server %s listening on %s", version, addr)
	if err := h.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
		log.Fatal("error: ", err)
	}
	store.Flush()
}

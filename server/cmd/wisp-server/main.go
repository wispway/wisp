package main

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/wispway/wisp/server/internal/api"
	"github.com/wispway/wisp/server/internal/config"
	"github.com/wispway/wisp/server/internal/crypto"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

func main() {
	cfg, err := config.LoadFromEnv()
	if err != nil {
		slog.Error("invalid server configuration", "err", err)
		os.Exit(1)
	}
	if cfg.DatabaseURL == "" {
		slog.Error("WISP_DATABASE_URL is required")
		os.Exit(1)
	}

	logger := newLogger(cfg.LogLevel)
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	pgStore, err := store.NewPostgres(ctx, cfg.DatabaseURL)
	cancel()
	if err != nil {
		logger.Error("failed to initialize database", "err", err)
		os.Exit(1)
	}
	defer pgStore.Close()

	if err := bootstrapAdmin(context.Background(), pgStore, cfg, logger); err != nil {
		logger.Error("failed to bootstrap initial admin", "err", err)
		os.Exit(1)
	}

	apiServer := api.NewServer(cfg, pgStore, logger)
	httpServer := &http.Server{
		Addr:              cfg.ListenAddr,
		Handler:           apiServer.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       30 * time.Second,
		WriteTimeout:      60 * time.Second,
		IdleTimeout:       120 * time.Second,
	}

	errCh := make(chan error, 1)
	go func() {
		logger.Info("wisp-server listening",
			"addr", cfg.ListenAddr,
			"requireInvite", cfg.RequireInvite,
			"maxSnapshots", cfg.MaxSnapshots,
		)
		if err := httpServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			errCh <- err
		}
	}()

	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)

	select {
	case sig := <-sigCh:
		logger.Info("shutdown signal received", "signal", sig.String())
	case err := <-errCh:
		logger.Error("server crashed", "err", err)
		os.Exit(1)
	}

	shutdownCtx, shutdownCancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer shutdownCancel()
	if err := httpServer.Shutdown(shutdownCtx); err != nil {
		logger.Error("graceful shutdown error", "err", err)
		os.Exit(1)
	}
	logger.Info("wisp-server stopped cleanly")
}

func bootstrapAdmin(ctx context.Context, st store.Store, cfg config.Config, logger *slog.Logger) error {
	if cfg.BootstrapAdminEmail == "" {
		return nil
	}
	email, err := model.NormalizeEmail(cfg.BootstrapAdminEmail)
	if err != nil {
		return err
	}
	username, err := model.NormalizeUsername(cfg.BootstrapAdminUsername, email)
	if err != nil {
		return err
	}
	pwHash, err := crypto.HashPassword(cfg.BootstrapAdminPassword)
	if err != nil {
		return err
	}
	uid, err := crypto.PrefixedID("usr")
	if err != nil {
		return err
	}
	now := time.Now().UTC()
	created, err := st.EnsureBootstrapAdmin(ctx, model.User{
		ID:           uid,
		Email:        email,
		Username:     username,
		PasswordHash: pwHash,
		Role:         model.RoleAdmin,
		Disabled:     false,
		CreatedAt:    now,
		UpdatedAt:    now,
	})
	if err != nil {
		return err
	}
	if created {
		logger.Info("bootstrapped initial admin account", "email", email, "username", username)
	}
	return nil
}

func newLogger(level string) *slog.Logger {
	var lv slog.Level
	switch level {
	case "debug":
		lv = slog.LevelDebug
	case "warn":
		lv = slog.LevelWarn
	case "error":
		lv = slog.LevelError
	default:
		lv = slog.LevelInfo
	}
	return slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: lv}))
}

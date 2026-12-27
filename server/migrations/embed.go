package migrations

import "embed"

// FS holds embedded SQL migration files executed automatically on PostgreSQL startup.
//
//go:embed *.sql
var FS embed.FS

package middleware

import (
	"net/http"
	"strconv"
	"sync"
	"time"
)

// RateLimiter implements a lightweight per-key fixed/sliding token bucket with lazy stale-key eviction.
type RateLimiter struct {
	mu           sync.Mutex
	buckets      map[string]*tokenBucket
	ratePerSec   float64
	burst        float64
	lastSweep    time.Time
	nowFn        func() time.Time
}

type tokenBucket struct {
	tokens   float64
	lastSeen time.Time
}

// NewRateLimiter creates a token-bucket limiter allowing `limit` requests per `window` with burst capacity `burst`.
func NewRateLimiter(limit int, window time.Duration, burst int) *RateLimiter {
	if limit <= 0 {
		limit = 60
	}
	if window <= 0 {
		window = time.Minute
	}
	if burst <= 0 {
		burst = limit
	}
	return &RateLimiter{
		buckets:    make(map[string]*tokenBucket),
		ratePerSec: float64(limit) / window.Seconds(),
		burst:      float64(burst),
		lastSweep:  time.Now(),
		nowFn:      time.Now,
	}
}

// Allow consumes one token for the given key. Returns allowed and retry-after seconds when rejected.
func (rl *RateLimiter) Allow(key string) (bool, int) {
	now := rl.nowFn()
	rl.mu.Lock()
	defer rl.mu.Unlock()

	if now.Sub(rl.lastSweep) > 5*time.Minute {
		for k, b := range rl.buckets {
			if now.Sub(b.lastSeen) > 15*time.Minute {
				delete(rl.buckets, k)
			}
		}
		rl.lastSweep = now
	}

	b, ok := rl.buckets[key]
	if !ok {
		rl.buckets[key] = &tokenBucket{
			tokens:   rl.burst - 1,
			lastSeen: now,
		}
		return true, 0
	}

	elapsed := now.Sub(b.lastSeen).Seconds()
	if elapsed > 0 {
		b.tokens += elapsed * rl.ratePerSec
		if b.tokens > rl.burst {
			b.tokens = rl.burst
		}
	}
	b.lastSeen = now

	if b.tokens >= 1 {
		b.tokens -= 1
		return true, 0
	}
	needed := (1 - b.tokens) / rl.ratePerSec
	retryAfter := int(needed) + 1
	if retryAfter < 1 {
		retryAfter = 1
	}
	return false, retryAfter
}

// LimitByIP wraps an http.Handler with per-IP rate limiting under a logical bucket namespace.
func (rl *RateLimiter) LimitByIP(namespace string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ip := ClientIPFromContext(r.Context())
		if ip == "" {
			ip = r.RemoteAddr
		}
		ok, retryAfter := rl.Allow(namespace + ":" + ip)
		if !ok {
			w.Header().Set("Retry-After", strconv.Itoa(retryAfter))
			writeJSONError(w, http.StatusTooManyRequests, "请求过于频繁，请稍后重试")
			return
		}
		next.ServeHTTP(w, r)
	})
}

package crypto

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"strings"
	"time"
)

// Claims defines the signed Access JWT payload.
type Claims struct {
	Generation int64  `json:"gen,omitempty"`
	Issuer     string `json:"iss"`
	Subject    string `json:"sub"` // user ID
	DeviceID   string `json:"did"`
	Role       string `json:"role"`
	TokenID    string `json:"jti"`
	IssuedAt   int64  `json:"iat"`
	Expires    int64  `json:"exp"`
}

type jwtHeader struct {
	Alg string `json:"alg"`
	Typ string `json:"typ"`
}

var (
	ErrInvalidToken = errors.New("invalid token")
	ErrExpiredToken = errors.New("token expired")
)

// SignAccessToken signs a compact HS256 JWT access token.
func SignAccessToken(secret []byte, userID, deviceID, role string, generation int64, now time.Time, ttl time.Duration) (string, time.Time, error) {
	jti, err := RandomHex(12)
	if err != nil {
		return "", time.Time{}, err
	}
	exp := now.Add(ttl)
	hdrBytes, err := json.Marshal(jwtHeader{Alg: "HS256", Typ: "JWT"})
	if err != nil {
		return "", time.Time{}, err
	}
	claimsBytes, err := json.Marshal(Claims{
		Generation: generation,
		Issuer:     "wisp-server",
		Subject:    userID,
		DeviceID:   deviceID,
		Role:       role,
		TokenID:    jti,
		IssuedAt:   now.Unix(),
		Expires:    exp.Unix(),
	})
	if err != nil {
		return "", time.Time{}, err
	}
	signingInput := base64.RawURLEncoding.EncodeToString(hdrBytes) + "." + base64.RawURLEncoding.EncodeToString(claimsBytes)
	sig := signHS256(secret, signingInput)
	return signingInput + "." + base64.RawURLEncoding.EncodeToString(sig), exp, nil
}

// ParseAccessToken verifies an HS256 JWT signature, algorithm, issuer, and expiration.
func ParseAccessToken(secret []byte, token string, now time.Time) (Claims, error) {
	parts := strings.Split(token, ".")
	if len(parts) != 3 {
		return Claims{}, ErrInvalidToken
	}
	hdrRaw, err := base64.RawURLEncoding.DecodeString(parts[0])
	if err != nil {
		return Claims{}, ErrInvalidToken
	}
	var hdr jwtHeader
	if err := json.Unmarshal(hdrRaw, &hdr); err != nil || hdr.Alg != "HS256" || hdr.Typ != "JWT" {
		return Claims{}, ErrInvalidToken
	}
	sigRaw, err := base64.RawURLEncoding.DecodeString(parts[2])
	if err != nil {
		return Claims{}, ErrInvalidToken
	}
	expectedSig := signHS256(secret, parts[0]+"."+parts[1])
	if !hmac.Equal(sigRaw, expectedSig) {
		return Claims{}, ErrInvalidToken
	}
	claimsRaw, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil {
		return Claims{}, ErrInvalidToken
	}
	var claims Claims
	if err := json.Unmarshal(claimsRaw, &claims); err != nil {
		return Claims{}, ErrInvalidToken
	}
	if claims.Issuer != "wisp-server" || claims.Subject == "" || claims.DeviceID == "" {
		return Claims{}, ErrInvalidToken
	}
	if now.Unix() >= claims.Expires {
		return Claims{}, ErrExpiredToken
	}
	return claims, nil
}

func signHS256(secret []byte, input string) []byte {
	mac := hmac.New(sha256.New, secret)
	_, _ = mac.Write([]byte(input))
	return mac.Sum(nil)
}

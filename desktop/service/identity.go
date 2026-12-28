package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"math/big"
	"net"
	"time"
)

// Loopback alone doesn't identify the listener. Rotate both credentials on
// every start. Only the public certificate and client token go to disk.
func newIdentity() (string, tls.Certificate, []byte, error) {
	token, err := generateRandomToken()
	if err != nil {
		return "", tls.Certificate{}, nil, err
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return "", tls.Certificate{}, nil, err
	}
	now := time.Now()
	template := &x509.Certificate{
		Subject:      pkix.Name{CommonName: ServiceName},
		SerialNumber: big.NewInt(now.UnixNano()), NotBefore: now.Add(-time.Minute), NotAfter: now.AddDate(10, 0, 0),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		IPAddresses: []net.IP{net.IPv4(127, 0, 0, 1)},
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		return "", tls.Certificate{}, nil, err
	}
	return token, tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, []byte(token + "\n" + base64.StdEncoding.EncodeToString(der)), nil
}

func listenControl(addr, dataDir, userSID string) (net.Listener, string, error) {
	if err := validateLoopbackHostPort(addr); err != nil {
		return nil, "", err
	}
	ln, err := net.Listen("tcp4", addr)
	if err != nil {
		return nil, "", err
	}
	token, cert, credentials, err := newIdentity()
	if err == nil {
		err = writeCredentials(dataDir, userSID, credentials)
	}
	if err != nil {
		_ = ln.Close()
		return nil, "", err
	}
	return tls.NewListener(ln, &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12}), token, nil
}

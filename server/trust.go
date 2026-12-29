package main

import (
	"crypto/sha256"
	"encoding/base64"
	"encoding/pem"
	"net/http"
	"os"
	"path/filepath"
	"strings"
)

// A home address such as plundarr.lan usually has a certificate from a private authority, which phones refuse.
// When Plundarr is given that authority's certificate, the code in Add a device carries its fingerprint, and the
// phone trusts it for this address only.

// authority is the certificate at PLUNDARR_CA, or ca.crt in the config folder. Empty when there is none.
func authority() (cert []byte, fingerprint string) {
	raw, err := os.ReadFile(env("PLUNDARR_CA", filepath.Join(env("PLUNDARR_CONFIG", "/config"), "ca.crt")))
	if err != nil {
		return nil, ""
	}
	for block, rest := pem.Decode(raw); block != nil; block, rest = pem.Decode(rest) {
		if block.Type == "CERTIFICATE" { // never hand out a key that happens to be in the same file
			sum := sha256.Sum256(block.Bytes)
			return pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: block.Bytes}), base64.RawURLEncoding.EncodeToString(sum[:])
		}
	}
	return nil, ""
}

// tvAddress is where a Chromecast finds Plundarr. It can't be told to trust a private authority, and often can't
// look up a home name either, so it needs a plain address.
// The public address is better, as nobody can listen in on it.
func tvAddress() string {
	if a := publicAddress(); a != "" {
		return a
	}
	return strings.TrimRight(env("PLUNDARR_CAST_URL", ""), "/")
}

func (s *Server) certificate(w http.ResponseWriter, r *http.Request) {
	cert, _ := authority()
	if cert == nil {
		fail(w, http.StatusNotFound, "Plundarr wasn't given a certificate to hand out.")
		return
	}
	w.Header().Set("Content-Type", "application/x-pem-file")
	w.Write(cert)
}

// trust is the part of a device's setup file that lets it use this address. Nil when it isn't needed.
func trust(r *http.Request, host string) map[string]any {
	cert, _ := authority()
	if cert == nil || !isHTTPS(r) || publicAddress() != "" {
		return nil
	}
	out := map[string]any{"ca:" + host: string(cert)}
	if tv := tvAddress(); tv != "" {
		out["tv:"+host] = tv
	}
	return map[string]any{"server_trust": out}
}

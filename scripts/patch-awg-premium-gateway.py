#!/usr/bin/env python3
"""Add the official libagw transport to the existing AmneziaWG Go runtime."""
from pathlib import Path
import sys

root = Path(sys.argv[1]).resolve()
go_root = root / "tools/libwg-go/amneziawg-go"
go_mod = go_root / "go.mod"
jni = root / "tools/libwg-go/jni.c"
java = root / "src/main/java/org/amnezia/awg/GoBackend.java"
go_file = go_root / "premium_gateway.go"

for path in (go_mod, jni, java):
    if not path.is_file():
        raise SystemExit(f"Required pinned AWG source file missing: {path}")

mod = go_mod.read_text(encoding="utf-8")
dependency = "github.com/amnezia-vpn/libagw v1.0.8"
if dependency not in mod:
    if "require (" not in mod:
        mod += "\nrequire " + dependency + "\n"
    else:
        mod = mod.replace("require (", "require (\n\t" + dependency, 1)
    go_mod.write_text(mod, encoding="utf-8")

go_source = r'''//go:build android

package main

/*
#include <stdlib.h>
*/
import "C"

import (
    "context"
    "encoding/json"
    "errors"
    "net/url"
    "strings"
    "time"

    "github.com/amnezia-vpn/libagw/gateway"
)

type kszGatewayConfig struct {
    GatewayEndpoint string   @@TAG@@json:"gateway_endpoint"@@TAG@@
    PublicKeyPEM string   @@TAG@@json:"public_key_pem"@@TAG@@
    S3PrimaryEndpoints []string @@TAG@@json:"s3_primary_endpoints"@@TAG@@
    S3FallbackEndpoints []string @@TAG@@json:"s3_fallback_endpoints"@@TAG@@
    RequestTimeoutMsecs int @@TAG@@json:"request_timeout_msecs"@@TAG@@
    ProxyRequestTimeoutMsecs int @@TAG@@json:"proxy_request_timeout_msecs"@@TAG@@
    ProxyStorageTimeoutMsecs int @@TAG@@json:"proxy_storage_timeout_msecs"@@TAG@@
    ProxyHealthTimeoutMsecs int @@TAG@@json:"proxy_health_timeout_msecs"@@TAG@@
}
type kszGatewayOptions struct {
    ServiceType string @@TAG@@json:"service_type"@@TAG@@
    UserCountryCode string @@TAG@@json:"user_country_code"@@TAG@@
}
type kszGatewayResult struct {
    OK bool @@TAG@@json:"ok"@@TAG@@
    Body string @@TAG@@json:"body,omitempty"@@TAG@@
    Trace string @@TAG@@json:"trace,omitempty"@@TAG@@
    Error string @@TAG@@json:"error,omitempty"@@TAG@@
}

func kszGatewayResultString(result kszGatewayResult) *C.char {
    data, err := json.Marshal(result)
    if err != nil {
        return C.CString("{\"ok\":false,\"error\":\"result_encoding_failed\"}")
    }
    return C.CString(string(data))
}

//export kszPremiumGatewayPost
func kszPremiumGatewayPost(configJSON, endpoint, payloadJSON, optionsJSON string) (result *C.char) {
    defer func() {
        if recover() != nil {
            result = C.CString("{\"ok\":false,\"error\":\"gateway_internal_error\"}")
        }
    }()
    if len(configJSON) == 0 || len(configJSON) > 64*1024 ||
        len(payloadJSON) == 0 || len(payloadJSON) > 64*1024 ||
        endpoint != "v1/config" {
        return kszGatewayResultString(kszGatewayResult{Error: "invalid_gateway_request"})
    }

    var cfg kszGatewayConfig
    if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
        return kszGatewayResultString(kszGatewayResult{Error: "invalid_gateway_environment"})
    }
    parsed, err := url.Parse(cfg.GatewayEndpoint)
    if err != nil || !strings.EqualFold(parsed.Hostname(), "gw.amnezia.org") ||
        parsed.User != nil || parsed.RawQuery != "" || parsed.Fragment != "" ||
        (parsed.Scheme != "https" && parsed.Scheme != "http") ||
        (parsed.Scheme == "http" && parsed.Port() != "" && parsed.Port() != "80") ||
        (parsed.Scheme == "https" && parsed.Port() != "" && parsed.Port() != "443") ||
        (parsed.Path != "" && parsed.Path != "/") || cfg.PublicKeyPEM == "" {
        return kszGatewayResultString(kszGatewayResult{Error: "gateway_environment_not_provisioned"})
    }

    var request struct {
        UserCountryCode string `json:"user_country_code"`
        ServiceType string `json:"service_type"`
        ServiceProtocol string `json:"service_protocol"`
        PublicKey string `json:"public_key"`
        AuthData struct {
            APIKey string `json:"api_key"`
        } `json:"auth_data"`
    }
    if err := json.Unmarshal([]byte(payloadJSON), &request); err != nil ||
        request.ServiceType != "amnezia-premium" || request.ServiceProtocol != "awg" ||
        len(request.UserCountryCode) != 2 || request.PublicKey == "" ||
        request.AuthData.APIKey == "" {
        return kszGatewayResultString(kszGatewayResult{Error: "invalid_premium_awg_payload"})
    }

    var opts kszGatewayOptions
    if err := json.Unmarshal([]byte(optionsJSON), &opts); err != nil ||
        opts.ServiceType != "amnezia-premium" ||
        len(opts.UserCountryCode) != 2 ||
        !strings.EqualFold(opts.UserCountryCode, request.UserCountryCode) {
        return kszGatewayResultString(kszGatewayResult{Error: "invalid_gateway_options"})
    }

    client := gateway.New(gateway.Config{
        GatewayEndpoint: cfg.GatewayEndpoint,
        PublicKeyPEM: []byte(cfg.PublicKeyPEM),
        S3PrimaryEndpoints: cfg.S3PrimaryEndpoints,
        S3FallbackEndpoints: cfg.S3FallbackEndpoints,
        RequestTimeout: time.Duration(cfg.RequestTimeoutMsecs) * time.Millisecond,
        ProxyRequestTimeout: time.Duration(cfg.ProxyRequestTimeoutMsecs) * time.Millisecond,
        ProxyStorageTimeout: time.Duration(cfg.ProxyStorageTimeoutMsecs) * time.Millisecond,
        ProxyHealthTimeout: time.Duration(cfg.ProxyHealthTimeoutMsecs) * time.Millisecond,
    })
    ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
    defer cancel()
    response, err := client.Post(ctx, endpoint, []byte(payloadJSON), gateway.PostOptions{
        ServiceType: opts.ServiceType,
        UserCountryCode: opts.UserCountryCode,
    })
    if err != nil {
        var gatewayErr *gateway.Error
        if errors.As(err, &gatewayErr) {
            return kszGatewayResultString(kszGatewayResult{Error: gateway.ErrorText(gatewayErr.Code), Trace: gatewayErr.Trace.String()})
        }
        return kszGatewayResultString(kszGatewayResult{Error: "gateway_request_failed"})
    }
    return kszGatewayResultString(kszGatewayResult{OK: true, Body: string(response.Body), Trace: response.Trace.String()})
}
'''.replace("@@TAG@@", chr(96))

if go_file.exists():
    existing = go_file.read_text(encoding="utf-8")
    if existing != go_source:
        raise SystemExit("premium_gateway.go exists with unexpected content; refusing overwrite")
else:
    go_file.write_text(go_source, encoding="utf-8")

jni_text = jni.read_text(encoding="utf-8")
if "Java_org_amnezia_awg_GoBackend_kszPremiumGatewayPost" not in jni_text:
    if "extern char *kszPremiumGatewayPost" not in jni_text:
        jni_text = jni_text.replace(
            "extern char *awgVersion();",
            "extern char *awgVersion();\nextern char *kszPremiumGatewayPost(struct go_string config, struct go_string endpoint, struct go_string payload, struct go_string options);",
            1,
        )
    jni_text += r"""

JNIEXPORT jstring JNICALL Java_org_amnezia_awg_GoBackend_kszPremiumGatewayPost(JNIEnv *env, jclass c, jstring config, jstring endpoint, jstring payload, jstring options)
{
    if (!config || !endpoint || !payload || !options)
        return NULL;
    const char *config_str = (*env)->GetStringUTFChars(env, config, 0);
    const char *endpoint_str = (*env)->GetStringUTFChars(env, endpoint, 0);
    const char *payload_str = (*env)->GetStringUTFChars(env, payload, 0);
    const char *options_str = (*env)->GetStringUTFChars(env, options, 0);
    if (!config_str || !endpoint_str || !payload_str || !options_str) {
        if (config_str) (*env)->ReleaseStringUTFChars(env, config, config_str);
        if (endpoint_str) (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_str);
        if (payload_str) (*env)->ReleaseStringUTFChars(env, payload, payload_str);
        if (options_str) (*env)->ReleaseStringUTFChars(env, options, options_str);
        return NULL;
    }
    char *result = kszPremiumGatewayPost(
        (struct go_string){.str = config_str, .n = (*env)->GetStringUTFLength(env, config)},
        (struct go_string){.str = endpoint_str, .n = (*env)->GetStringUTFLength(env, endpoint)},
        (struct go_string){.str = payload_str, .n = (*env)->GetStringUTFLength(env, payload)},
        (struct go_string){.str = options_str, .n = (*env)->GetStringUTFLength(env, options)}
    );
    (*env)->ReleaseStringUTFChars(env, config, config_str);
    (*env)->ReleaseStringUTFChars(env, endpoint, endpoint_str);
    (*env)->ReleaseStringUTFChars(env, payload, payload_str);
    (*env)->ReleaseStringUTFChars(env, options, options_str);
    if (!result)
        return NULL;
    jstring output = (*env)->NewStringUTF(env, result);
    free(result);
    return output;
}
"""
    jni.write_text(jni_text, encoding="utf-8")

java_text = java.read_text(encoding="utf-8")
if "kszPremiumGatewayPost" not in java_text:
    java_text = java_text.replace(
        "    public static native String awgVersion();",
        "    public static native String awgVersion();\n\n    public static native String kszPremiumGatewayPost(String configJson, String endpoint, String payloadJson, String optionsJson);",
        1,
    )
    java.write_text(java_text, encoding="utf-8")

print("Premium Gateway transport bridge added to the existing AmneziaWG Go runtime (libagw v1.0.8).")

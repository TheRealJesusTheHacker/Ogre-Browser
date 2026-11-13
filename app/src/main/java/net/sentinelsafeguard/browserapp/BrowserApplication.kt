package net.sentinelsafeguard.browserapp

import android.app.Application

// Deliberately empty of machinery: no analytics SDK, no crash
// reporter, no telemetry initializer is attached here — in this
// app that absence IS the feature, and it is verified by the
// dependency audit in PROGRAM-RECORD.md. The Gecko runtime is
// created lazily by BrowserRuntime on first use.
class BrowserApplication : Application()

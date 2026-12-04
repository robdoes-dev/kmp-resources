// "KMP Screenshot Helper": a tiny app that holds the macOS screen recording permission for the screenshot run,
// so neither the terminal nor the IDE needs it. run.sh builds it into an ad-hoc signed app bundle and starts it
// with `open`; macOS then attributes screen recording to this app (bundle id below), and run.sh revokes it again
// with `tccutil reset ScreenCapture <bundle id>` afterwards.
//
//   <app> check <dir>    writes <dir>/status: "granted" or "denied"
//   <app> request <dir>  like check, and asks macOS to add the app to Settings > Screen Recording
//   <app> serve <dir>    captures until <dir>/stop exists: for every <dir>/requests/<id>.req with
//                        "x y width height <png path>" it runs `screencapture -R` and deletes the request
import CoreGraphics
import Foundation

let args = CommandLine.arguments
guard args.count >= 3 else { exit(2) }
let mode = args[1]
let dir = URL(fileURLWithPath: args[2])
let fm = FileManager.default

func writeStatus() {
    let granted = CGPreflightScreenCaptureAccess()
    try? (granted ? "granted" : "denied").write(to: dir.appendingPathComponent("status"), atomically: true, encoding: .utf8)
}

switch mode {
case "check":
    writeStatus()
case "request":
    if !CGPreflightScreenCaptureAccess() { _ = CGRequestScreenCaptureAccess() }
    writeStatus()
case "serve":
    let requests = dir.appendingPathComponent("requests")
    try? fm.createDirectory(at: requests, withIntermediateDirectories: true)
    try? "serving".write(to: dir.appendingPathComponent("status"), atomically: true, encoding: .utf8)
    while !fm.fileExists(atPath: dir.appendingPathComponent("stop").path) {
        let files = (try? fm.contentsOfDirectory(at: requests, includingPropertiesForKeys: nil)) ?? []
        for file in files where file.pathExtension == "req" {
            guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
            let parts = text.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: " ", maxSplits: 4).map(String.init)
            if parts.count == 5 {
                let task = Process()
                task.executableURL = URL(fileURLWithPath: "/usr/sbin/screencapture")
                task.arguments = ["-x", "-t", "png", "-R\(parts[0]),\(parts[1]),\(parts[2]),\(parts[3])", parts[4]]
                try? task.run()
                task.waitUntilExit()
            }
            try? fm.removeItem(at: file)
        }
        Thread.sleep(forTimeInterval: 0.1)
    }
default:
    exit(2)
}

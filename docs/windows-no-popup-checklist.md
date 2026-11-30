# Windows No-Popup Checklist

## Purpose

This checklist is used to verify that `jrunmock` does not create extra black console windows on Windows when it starts child processes.

## What The Script Checks

Script path:

```powershell
.\scripts\verify_windows_no_popup.ps1
```

It will:

1. Compile `ObserveDemo.java`
2. Start `ObserveDemo` in the background
3. Run these `jrunmock` commands:
   - `help --format text`
   - `list`
   - `daemon-ping`
   - `sc --pid <pid> ObserveDemo --format json`
   - `jad --pid <pid> ObserveDemo --format json`
4. Poll visible `conhost.exe` windows during each command
5. Write logs and a JSON report under `logs/no-popup-<timestamp>/`

## Manual Observation

While the script is running, watch the desktop:

- No extra `cmd.exe` or PowerShell window should appear
- No separate black console should flash during daemon startup
- No separate black console should appear during Arthas attach

## Result Interpretation

Open the generated `report.json`.

- `success = true`: no new visible console window was detected and all checks exited with code `0`
- `popup_detected = true`: at least one command created a visible console host window during execution
- `exit_code != 0`: the command itself failed, so popup verification is not complete


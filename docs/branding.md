# EX Pilot naming transition

The public product name is **EX Pilot** (previously Execvori EX). The repository moved in place
from `xzcode/execvori-ex` to [`xzcode/ex-pilot`](https://github.com/xzcode/ex-pilot). Repository ID
`1477618665` and default branch `master` are unchanged. The branding implementation was developed
on M12's PR #11 and is now integrated into `master` with M3–M12 through
[PR #12](https://github.com/xzcode/ex-pilot/pull/12). The separately authorized merge and its
source/CI identities are recorded in [integration verification](verification/integration.md).

## Public names and downloads

Web/desktop window titles, About information, CLI help/version output, device pairing instructions,
demo output and active operating-guide prose use EX Pilot. Current repository/SCM/navigation URLs
use `xzcode/ex-pilot`. Historical source/artifact identifiers and contributor attribution are retained.

The native CI exports these public filenames from the verified package version and architecture:

| Platform | Current candidate filename |
| --- | --- |
| Linux x64 | `EX-Pilot-0.17.0-linux-x64.deb` |
| Windows x64 | `EX-Pilot-0.17.0-windows-x64.exe` |
| macOS ARM64 | `EX-Pilot-0.17.0-macos-arm64.dmg` |
| macOS Intel | `EX-Pilot-0.17.0-macos-x64.dmg` |

The Debian and NSIS downloads retain the built package bytes. The macOS DMG retains the full
`EX Pilot.app` directory and executable permissions. Native CI exercises the actual installed
or extracted application before publishing its candidate. macOS development bundles are ad-hoc
sealed and checked for integrity, not Developer ID signed or notarized; this is not a trusted
public release or an automatic updater.

## Installation and data compatibility

The Tauri `productName` remains `Execvori EX`. It is an installation identity as well as display
metadata: the pinned Tauri NSIS template derives its uninstall/remembered-install registry keys,
default installation location and shortcuts from it; Debian derives its package name and resource
layout from it. Changing only the bundle identifier would not preserve these installation records.
Installer dialogs and Windows installed-program entries can retain the legacy name in this stage.
The macOS-specific configuration overrides `productName` to `EX Pilot`, giving the actual bundle
and Finder entry the name `EX Pilot.app`, while retaining `io.execvori.desktop` and the data path.
Linux desktop-menu metadata also uses EX Pilot. This is not a Windows/Linux installation-identity
migration, and it does not remove existing application data or the old macOS application.

The following compatibility identities also remain unchanged:

- Native identifier `io.execvori.desktop`, executable and Java/Rust/npm coordinates.
- Database/user-data locations, CLI commands, configuration/environment keys and process arguments.
- Browser/Worker/MCP protocol identities, headers, cookie names and managed-worktree lock prefixes.
- Package inventory `product: "Execvori EX"`, validated consistently by the Python packager and Rust shell.
- Approved brand source bytes, non-macOS icon exports, NOTICE copyright attribution and historical verification names.

M17 changes only the macOS icon framing/export around the retained mark, as described in
[macOS icon framing](macos-icon.md). The new ICNS bytes have their own provenance and pending
native Dock acceptance; they are not claimed to match the older exported ICNS byte for byte.

## Verification

The original branding commit `92d1cdea` passed all three native jobs but failed the foundation
CLI smoke check on all three core jobs because that check still expected the old display name.
The correction checks EX Pilot and retains the actual CLI invocation and remaining acceptance gates.
See [branding verification](verification/branding.md) for the correction's precise source, commands
and outcomes; original M12 acceptance remains in [M12 verification](verification/m12.md).

Keep historical evidence, locked logo assets and installation compatibility identities intact.
The branding change and the later milestone integration have separate acceptance records; neither
changes the package's DEVELOPMENT channel, signing status or deferred provider acceptance.

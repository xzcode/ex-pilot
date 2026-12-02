# EX Pilot naming transition

The public product name is **EX Pilot** (previously Execvori EX). The repository moved in place
from `xzcode/execvori-ex` to [`xzcode/ex-pilot`](https://github.com/xzcode/ex-pilot). Repository ID
`1477618665` and default branch `master` are unchanged. M12 development remains in draft PR #11;
the branding work does not merge the earlier stacked milestone branches.

## Public names and downloads

Web/desktop window titles, About information, CLI help/version output, device pairing instructions,
demo output and active operating-guide prose use EX Pilot. Current repository/SCM/navigation URLs
use `xzcode/ex-pilot`. Historical source/artifact identifiers and contributor attribution are retained.

The native CI exports these public filenames from the verified package version and architecture:

| Platform | Current candidate filename |
| --- | --- |
| Linux x64 | `EX-Pilot-0.12.0-linux-x64.deb` |
| Windows x64 | `EX-Pilot-0.12.0-windows-x64.exe` |
| macOS ARM64 | `EX-Pilot-0.12.0-macos-arm64.tar.gz` |

The Debian and NSIS downloads retain the built package bytes. The macOS archive retains the full
application directory and executable permissions. Native CI still exercises the actual installed
or extracted application before publishing its candidate. These are unsigned development artifacts,
not a signed release or an automatic updater.

## Installation and data compatibility

The Tauri `productName` remains `Execvori EX`. It is an installation identity as well as display
metadata: the pinned Tauri NSIS template derives its uninstall/remembered-install registry keys,
default installation location and shortcuts from it; Debian derives its package name and resource
layout from it. Changing only the bundle identifier would not preserve these installation records.
Installer dialogs, Windows installed-program entries and the internal macOS `Execvori EX.app`
directory can therefore retain the legacy name in this stage.

Linux desktop-menu and macOS bundle display metadata use EX Pilot independently of those internal
keys. A complete installation-identity migration requires its own old-to-new upgrade acceptance;
the external filename change does not claim to implement that migration.

The following compatibility identities also remain unchanged:

- Native identifier `io.execvori.desktop`, executable and Java/Rust/npm coordinates.
- Database/user-data locations, CLI commands, configuration/environment keys and process arguments.
- Browser/Worker/MCP protocol identities, headers, cookie names and managed-worktree lock prefixes.
- Package inventory `product: "Execvori EX"`, validated consistently by the Python packager and Rust shell.
- Existing icon bytes, brand provenance, NOTICE copyright attribution and historical verification names.

## Verification

The original branding commit `92d1cdea` passed all three native jobs but failed the foundation
CLI smoke check on all three core jobs because that check still expected the old display name.
The correction checks EX Pilot and retains the actual CLI invocation and remaining acceptance gates.
See [branding verification](verification/branding.md) for the correction's precise source, commands
and outcomes; original M12 acceptance remains in [M12 verification](verification/m12.md).

Do not rewrite historical evidence, move the locked logo assets or merge milestone branches to
perform branding. Carry these compatibility decisions forward when the milestone stack is integrated.

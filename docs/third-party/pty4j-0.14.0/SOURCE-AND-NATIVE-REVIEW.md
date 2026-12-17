# JetBrains pty4j 0.14.0 — supplementary distribution materials

This dependency is distributed separately from EX Pilot's Apache-2.0 code.
Its published Maven POM identifies Eclipse Public License 1.0. The accompanying
LICENSE and NOTICE are unmodified upstream files from revision
77314d8459911ac52dcce5388235f02a4546afe2 (VERSION = 0.14.0).

Obtain the published Java/Kotlin source corresponding to the Maven artifact:
https://repo.maven.apache.org/maven2/org/jetbrains/pty4j/pty4j/0.14.0/pty4j-0.14.0-sources.jar

The upstream project including native source/build files is available at:
https://github.com/JetBrains/pty4j/tree/77314d8459911ac52dcce5388235f02a4546afe2

Revision archive:
https://codeload.github.com/JetBrains/pty4j/tar.gz/77314d8459911ac52dcce5388235f02a4546afe2

provenance.json records SHA-256 of the binary artifact, published sources and
each of its 24 native binary entries. Each native entry was byte-compared
against the matching os/ path of the upstream revision. The source JAR's
48 matching and 5 differing Java/Kotlin files are recorded separately;
the revision is not claimed to be the exact build source for every Java file.
Use the published source JAR for Java/Kotlin source.

Additional native components include WinPTY (https://github.com/rprichard/winpty)
and Microsoft's OpenConsole/ConPTY implementation
(https://github.com/microsoft/terminal). The upstream binary inventory alone
does not establish the precise component revisions or all applicable
third-party notices. Their complete redistribution review remains a release
gate. Do not promote a package on the strength of this supplementary
inventory alone. This is an engineering provenance record, not legal advice.

The native and Java components are supplied without warranty under the
applicable upstream licenses. Preserve the license and notice files and
source-availability information with the distributed binary.

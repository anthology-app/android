Argon2 reference C implementation, upstream tag 20190702, revision
62358ba2123abd17fccf2a108a301d4b52c01a7c:
https://github.com/P-H-C/phc-winner-argon2

Library sources with trailing whitespace/extra EOF newline normalized
(command-line/test programs omitted); no code changes. See
vendor/LICENSE. Built locally with the pinned Android NDK, pthread lanes enabled,
-O3, and 16 KiB ELF alignment. No build-time upstream fetch or runtime download.
The JNI wrapper accepts only bounded KeePass Argon2 v1.3 derivation, with a
32-byte composite key and salt. It neither receives passwords nor opens files.

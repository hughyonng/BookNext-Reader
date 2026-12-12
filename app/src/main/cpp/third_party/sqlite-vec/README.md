# sqlite-vec

Vendored from `asg017/sqlite-vec` version `0.1.10-alpha.4` for the BookNext
Android `knowledge_search.db` index.

The extension is compiled into `libbnmt.so` with the extension API (not the
SQLite core), then registered on Bundled SQLite through
`sqlite3_auto_extension`.

License: MIT / Apache-2.0. The corresponding license files are in this
directory. `sqlite3.h` and `sqlite3ext.h` are from the SQLite amalgamation
used only as compile-time headers.

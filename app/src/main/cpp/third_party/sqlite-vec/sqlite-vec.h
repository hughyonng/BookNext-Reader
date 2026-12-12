#ifndef SQLITE_VEC_H
#define SQLITE_VEC_H

#include "sqlite3ext.h"

#define SQLITE_VEC_API
#define SQLITE_VEC_VERSION "v0.1.10-alpha.4"
#define SQLITE_VEC_DATE ""
#define SQLITE_VEC_SOURCE "BookNext bundled sqlite-vec"
#define SQLITE_VEC_VERSION_MAJOR 0
#define SQLITE_VEC_VERSION_MINOR 1
#define SQLITE_VEC_VERSION_PATCH 10

#ifdef __cplusplus
extern "C" {
#endif

SQLITE_VEC_API int sqlite3_vec_init(
    sqlite3 *db,
    char **pzErrMsg,
    const sqlite3_api_routines *pApi
);

#ifdef __cplusplus
}
#endif

#endif

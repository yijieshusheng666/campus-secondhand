#!/bin/sh
set -eu
umask 077
# Altare might mount data as root. Create only the dedicated directories, never
# recursively chown or overwrite an existing deployment's files.
for p in /run/secondhand /tmp/nginx; do
    test ! -L "$p" || exit 1
    install -d -m 0700 -o campus -g campus "$p"
done
if [ "${CAMPUS_DEPLOY_MODE:-probe}" = "serve" ]; then
    test ! -L /data || exit 1
    install -d -m 0700 -o campus -g campus /data
fi
exec setpriv --reuid 10001 --regid 10001 --clear-groups --no-new-privs python /opt/secondhand/runtime.py

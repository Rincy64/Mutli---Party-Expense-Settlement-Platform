#!/bin/sh
cd "$(dirname "$0")"
(sleep 4; open http://localhost:8080 2>/dev/null || xdg-open http://localhost:8080 2>/dev/null) &
exec java Server.java

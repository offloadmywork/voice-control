#!/bin/bash
cd ~/projects/voice-control
source venv/bin/activate
while true; do
    echo "$(date): Starting HTTP server on port 9090..."
    python -m http.server 9090
    echo "$(date): HTTP server crashed, restarting in 2s..."
    sleep 2
done

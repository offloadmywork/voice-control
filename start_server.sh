#!/bin/bash
cd ~/projects/voice-control
source venv/bin/activate
while true; do
    echo "$(date): Starting voice server..."
    python server.py 2>&1 | tee -a server.log
    echo "$(date): Server crashed, restarting in 2s..."
    sleep 2
done

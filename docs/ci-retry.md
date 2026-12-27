# CI retry record

2026-12-27: Re-run the pending main application publication after transient CI publication authentication failures. No application source or workflow behavior was changed for this retry.

Retry the pending build once after a concurrent Store catalog publication made the earlier compatibility snapshot stale. Keep all application source and validation gates unchanged.

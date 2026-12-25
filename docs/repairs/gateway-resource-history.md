# Gateway resource history

The Status panel displays session CPU, RAM, qualified NVIDIA GPU/VRAM and
temperature measurements. Linux CPU temperature uses explicitly CPU-labelled
thermal zones. NVIDIA temperature is read from the same qualified device as
GPU utilization. Unsupported sensors and failed probes remain unmeasured,
including CPU temperatures on Windows.

The phone retains the latest observation per UTC hour for up to seven days
while Status is open. The 24-hour and 7-day ranges use these hourly points.
Short ranges use session observations. The encrypted history is bound to the
selected connection and Gateway instance and stored in the app's no-backup
directory with a dedicated Android Keystore key. A denied dashboard request
clears stored history. Restarted Gateway instances begin a new history.
No background polling is scheduled. Long-range points do not represent hourly
averages or continuous monitoring.

Focused host tests cover CPU zone filtering, GPU temperature validation and
the existing resource endpoints. Android unit tests cover hourly retention,
missing samples and restart isolation. Device visual testing and full hosted
CI remain required for qualification.

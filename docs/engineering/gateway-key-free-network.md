# Key-free Gateway network access

On the Windows PC, enable the Gateway's open network mode on a trusted private network. Enable Image Rendering and ensure a compatible image model is installed. Update both the Gateway and Android app to versions supporting this mode.

On Android, add or select the Gateway's reachable address in Connection settings. No image API key or phone pairing is required. In Image Studio, choose Gateway and refresh models.

Open network mode allows devices that can reach the listener to use its shared services. Keep it on a trusted LAN or private VPN and restrict the Windows firewall accordingly. Image jobs are associated with the socket peer address, which is not a verified user identity. Devices sharing an address can share access to those jobs. A changed address may prevent resuming a job. Privileged administration and engineering controls retain their authorization requirements.

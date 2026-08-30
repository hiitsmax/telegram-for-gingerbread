# Tools

## Gingerbread VM (Apple Silicon)

The VM uses the official classic QEMU engine with Android 2.3.7/API 10 ARMv7 and a profile close to the Galaxy Next Turbo: 240×320 ldpi, 278 MiB RAM, one CPU, and a 256 MiB SD card. On Apple Silicon it runs through Rosetta without hardware acceleration.

From the repository root:

```sh
tools/gingerbread-vm.sh setup
tools/gingerbread-vm.sh run
# in another terminal
tools/gingerbread-vm.sh install
```

The profile reproduces the Android, ABI, and display constraints, not the Broadcom SoC or Samsung drivers.

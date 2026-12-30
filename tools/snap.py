"""Screenshot of the ESP32 display over serial.  python tools/snap.py [COM5] [out.png]
Needs: pip install pyserial pillow. Takes ~15 s (the picture is 153,600 bytes at 115200 baud)."""
import sys, time
import serial
from PIL import Image

port = sys.argv[1] if len(sys.argv) > 1 else "COM5"
out = sys.argv[2] if len(sys.argv) > 2 else "esp_screen.png"
W, H = 320, 240
ser = serial.Serial()
ser.port, ser.baudrate, ser.timeout = port, 115200, 1
ser.dtr = False  # opening the port must not reset the board
ser.rts = False
ser.open()
ser.reset_input_buffer()
ser.write(b"s")
buf = b""
deadline = time.time() + 40
while time.time() < deadline and b"SNAP_BEGIN\n" not in buf:
    buf += ser.read(4096)
start = buf.find(b"SNAP_BEGIN\n")
if start < 0:
    sys.exit("no snapshot header received (is the firmware new enough? serial monitor closed?)")
buf = buf[start + len(b"SNAP_BEGIN\n"):]
while len(buf) < W * H * 2 and time.time() < deadline + 20:
    buf += ser.read(8192)
raw = buf[:W * H * 2]
if len(raw) < W * H * 2:
    sys.exit(f"short picture: {len(raw)} bytes")
img = Image.new("RGB", (W, H))
px = img.load()
for i in range(W * H):
    v = (raw[2 * i] << 8) | raw[2 * i + 1]  # sprite is big endian
    r, g, b = (v >> 11) & 31, (v >> 5) & 63, v & 31
    px[i % W, i // W] = (r * 255 // 31, g * 255 // 63, b * 255 // 31)
img.save(out)
print("saved", out)

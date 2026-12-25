"""Minimal uncompressed Minecraft 26.4.1 test client for the loopback lab only."""
from contextlib import contextmanager
import io
import socket
import struct
import uuid

PROTOCOL = 779
NAME = 'MetricsSmoke'
# Mojang's offline profile ID for our synthetic name. Used only to identify the smoke sample.
ID = uuid.UUID('411d9fe9-8d66-37c0-8784-258492d34f22')


def varint(number):
    out = bytearray()
    while number > 0x7f:
        out.append((number & 0x7f) | 0x80)
        number >>= 7
    return bytes(out) + bytes([number])


def read_varint(stream):
    result = 0
    for shift in range(0, 35, 7):
        value = stream.read(1)
        if not value:
            raise EOFError('Minecraft closed the lab connection')
        result |= (value[0] & 0x7f) << shift
        if value[0] < 0x80:
            return result
    raise ValueError('Long VarInt in lab packet')


def string(value):
    encoded = value.encode('utf-8')
    return varint(len(encoded)) + encoded


@contextmanager
def join(port):
    with socket.create_connection(('127.0.0.1', port), timeout=10) as conn, conn.makefile('rb') as rx:
        def send(packet_id, payload=b''):
            packet = varint(packet_id) + payload
            conn.sendall(varint(len(packet)) + packet)

        def packet():
            size = read_varint(rx)
            if not 0 < size <= 2_097_152:
                raise ValueError(f'Unexpected lab packet length {size}')
            data = io.BytesIO(rx.read(size))
            return read_varint(data), data.read()

        send(0, varint(PROTOCOL) + string('localhost') + struct.pack('>H', port) + varint(2))
        send(0, string(NAME) + ID.bytes)
        for _ in range(16):
            pid, _ = packet()
            if pid == 2:  # login finished
                send(3)  # acknowledge login
                break
            if pid == 6:  # 26.4 login transport options
                send(5)  # options applied (defaults)
            elif pid in (0, 1, 3):
                raise AssertionError(f'Unexpected login packet {pid} (requires an offline, uncompressed lab)')
        else:
            raise AssertionError('No login-finished packet')

        for _ in range(256):
            pid, payload = packet()
            if pid == 15:  # select no known packs; server then sends all configuration data
                send(7, b'\x00')
            elif pid == 4:
                send(4, payload)
            elif pid == 5:
                send(5, payload)
            elif pid == 3:  # configuration finished
                send(3)
                yield
                return
            elif pid == 2:
                raise AssertionError('Test player disconnected during configuration')
        raise AssertionError('No configuration-finished packet')

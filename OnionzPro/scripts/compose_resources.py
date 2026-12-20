# SPDX-License-Identifier: GPL-3.0-only
# Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Join pinned Gecko resources (0x7f) and separately linked app resources (0x80)."""
import struct


def require(condition, message):
    if not condition:
        raise ValueError(message)


def chunks(data, start, end):
    while start < end:
        require(start + 8 <= end, "Truncated Android resource chunk")
        kind, header, size = struct.unpack_from("<HHI", data, start)
        require(8 <= header <= size and start + size <= end, "Invalid Android resource chunk")
        yield kind, header, start, size
        start += size
    require(start == end, "Incomplete Android resource table")


def split_table(data, package_id):
    require(struct.unpack_from("<HHII", data) == (2, 12, len(data), 1), "Expected one linked package")
    pool, package = list(chunks(data, 12, len(data)))
    require(pool[:2] == (1, 28) and package[0] == 0x0200, "Unexpected string pool or package")
    require(struct.unpack_from("<I", data, package[2] + 8)[0] == package_id, "Unexpected package ID")
    return data[pool[2]:pool[2] + pool[3]], bytearray(data[package[2]:])


def pool_values(pool):
    count, styles, flags, strings, style_offset = struct.unpack_from("<IIIII", pool, 8)
    require(styles == 0 and style_offset == 0, "Unexpected styled global string pool")
    require(flags & 0x100 == 0x100, "Expected a UTF-8 global string pool")
    require(strings >= 28 + count * 4, "Invalid global string data offset")
    return struct.unpack_from("<" + "I" * count, pool, 28), pool[strings:]


def offset_app_strings(package, offset, count):
    package_header = struct.unpack_from("<H", package, 2)[0]
    for kind, header, start, size in chunks(package, package_header, len(package)):
        if kind != 0x0201:
            continue
        flags = package[start + 9]
        require(flags == 0, "Unrecognised compact/sparse app resource chunks")
        entries, entry_start = struct.unpack_from("<II", package, start + 12)
        require(header + entries * 4 <= entry_start <= size, "Invalid app entry offsets")
        for index in range(entries):
            relative = struct.unpack_from("<I", package, start + header + 4 * index)[0]
            if relative == 0xFFFFFFFF:
                continue
            entry = start + entry_start + relative
            require(entry + 8 <= start + size, "Truncated app resource entry")
            entry_size, entry_flags = struct.unpack_from("<HH", package, entry)
            require(entry_flags & 8 == 0, "Unrecognised compact app entry")
            value = entry + entry_size
            if entry_flags & 1:
                require(entry_size >= 16, "Invalid app bag entry")
                items = struct.unpack_from("<I", package, entry + 12)[0]
                value += 4
                stride = 12
            else:
                items, stride = 1, 8
            require(value + items * stride <= start + size + stride - 8, "Truncated app values")
            for item in range(items):
                v = value + item * stride
                value_size, _, value_type, data = struct.unpack_from("<HBBI", package, v)
                require(value_size == 8, "Invalid app resource value")
                if value_type == 3:
                    require(data < count, "String index outside the app pool")
                    struct.pack_into("<I", package, v + 4, data + offset)


def remap_app_paths(offsets, strings, paths):
    def length_at(position):
        first = strings[position]
        if first < 128:
            return first, position + 1
        return ((first & 127) << 8) | strings[position + 1], position + 2

    def length_code(length):
        if length < 128:
            return bytes((length,))
        return bytes((128 | (length >> 8), length & 255))

    updated = bytearray()
    positions = []
    for position in offsets:
        _, second = length_at(position)
        length, start = length_at(second)
        end = start + length
        require(end < len(strings) and strings[end] == 0, "Truncated app global string")
        value = strings[start:end]
        new = paths.get(value)
        positions.append(len(updated))
        if new is None:
            updated.extend(strings[position:end + 1])
        else:
            updated.extend(length_code(len(new)) * 2 + new + b"\x00")
    updated.extend(b"\x00" * (-len(updated) % 4))
    return tuple(positions), updated


def join_tables(engine, app, paths=None):
    engine_pool, engine_package = split_table(engine, 0x7F)
    app_pool, app_package = split_table(app, 0x80)
    engine_offsets, engine_strings = pool_values(engine_pool)
    app_offsets, app_strings = pool_values(app_pool)
    if paths:
        app_offsets, app_strings = remap_app_paths(app_offsets, app_strings, paths)
    offset_app_strings(app_package, len(engine_offsets), len(app_offsets))
    offsets = engine_offsets + tuple(len(engine_strings) + item for item in app_offsets)
    indexed = struct.pack("<" + "I" * len(offsets), *offsets)
    strings = engine_strings + app_strings
    header = struct.pack("<HHIIIIII", 1, 28, 28 + len(indexed) + len(strings),
                         len(offsets), 0, 0x100, 28 + len(indexed), 0)
    data = header + indexed + strings + engine_package + app_package
    return struct.pack("<HHII", 2, 12, 12 + len(data), 2) + data

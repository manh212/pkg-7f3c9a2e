import re
import struct


def uleb(data, offset):
    value, shift = 0, 0
    while True:
        byte = data[offset]
        offset += 1
        value |= (byte & 127) << shift
        if not byte & 128:
            return value, offset
        shift += 7


def reference_reader(data, types, fields, methods, protos):
    sections = {}
    map_offset = struct.unpack_from("<I", data, 52)[0]
    if map_offset:
        count = struct.unpack_from("<I", data, map_offset)[0]
        for index in range(count):
            kind, _, size, offset = struct.unpack_from("<HHII", data, map_offset + 4 + index * 12)
            sections[kind] = (size, offset)
    handles = []
    size, offset = sections.get(8, (0, 0))
    for index in range(size):
        kind, _, member, _ = struct.unpack_from("<HHHH", data, offset + index * 8)
        handles.append((kind, member))
    size, offset = sections.get(7, (0, 0))
    sites = [struct.unpack_from("<I", data, offset + index * 4)[0] for index in range(size)]

    def handle(index, refs):
        kind, member = handles[index]
        refs[1 if kind <= 3 else 2].add((fields if kind <= 3 else methods)[member])

    def encoded(offset, refs):
        header = data[offset]
        offset += 1
        kind, length = header & 31, (header >> 5) + 1
        if kind == 28:
            return array(offset, refs)
        if kind == 29:
            type_index, offset = uleb(data, offset)
            refs[0].add(types[type_index])
            count, offset = uleb(data, offset)
            for _ in range(count):
                _, offset = uleb(data, offset)
                offset = encoded(offset, refs)
            return offset
        if kind in (30, 31):
            return offset
        value = int.from_bytes(data[offset:offset + length], "little")
        if kind == 22:
            handle(value, refs)
        elif kind == 21:
            refs[0].update(re.findall(r"L[^;]+;", protos[value]))
        elif kind == 24:
            refs[0].add(types[value])
        elif kind in (25, 27):
            refs[1].add(fields[value])
        elif kind == 26:
            refs[2].add(methods[value])
        return offset + length

    def array(offset, refs):
        count, offset = uleb(data, offset)
        for _ in range(count):
            offset = encoded(offset, refs)
        return offset

    widths = [1] * 256
    for opcode in (2, 5, 8, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23, 0x29, 0xfe, 0xff):
        widths[opcode] = 2
    for start, end in ((0x2d, 0x3e), (0x44, 0x6e), (0x90, 0xb0), (0xd0, 0xe3)):
        widths[start:end] = [2] * (end - start)
    for opcode in (3, 6, 9, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a, 0x2b, 0x2c, 0xfc, 0xfd):
        widths[opcode] = 3
    widths[0x6e:0x73] = [3] * 5
    widths[0x74:0x79] = [3] * 5
    widths[0x18], widths[0xfa], widths[0xfb] = 5, 4, 4
    invalid = set(range(0x3e, 0x44)) | {0x73, 0x79, 0x7a} | set(range(0xe3, 0xfa))

    def code(offset, refs):
        size = struct.unpack_from("<I", data, offset + 12)[0]
        words = struct.unpack_from("<" + "H" * size, data, offset + 16)
        position = 0
        while position < size:
            word = words[position]
            opcode = word & 255
            width = widths[opcode]
            if opcode in invalid:
                raise ValueError(f"Unsupported DEX opcode {opcode:02x}")
            if opcode == 0 and word:
                if word == 0x100:
                    width = 4 + words[position + 1] * 2
                elif word == 0x200:
                    width = 2 + words[position + 1] * 4
                elif word == 0x300:
                    count = words[position + 2] | words[position + 3] << 16
                    width = 4 + (count * words[position + 1] + 1) // 2
                else:
                    raise ValueError("Invalid DEX payload")
            elif opcode in (0x1c, 0x1f, 0x20, 0x22, 0x23, 0x24, 0x25):
                refs[0].add(types[words[position + 1]])
            elif 0x52 <= opcode <= 0x6d:
                refs[1].add(fields[words[position + 1]])
            elif 0x6e <= opcode <= 0x72 or 0x74 <= opcode <= 0x78 or opcode in (0xfa, 0xfb):
                refs[2].add(methods[words[position + 1]])
                if opcode in (0xfa, 0xfb):
                    refs[0].update(re.findall(r"L[^;]+;", protos[words[position + 3]]))
            elif opcode in (0xfc, 0xfd):
                array(sites[words[position + 1]], refs)
            elif opcode == 0xfe:
                handle(words[position + 1], refs)
            elif opcode == 0xff:
                refs[0].update(re.findall(r"L[^;]+;", protos[words[position + 1]]))
            if position + width > size:
                raise ValueError("Truncated DEX instruction")
            position += width
        tries = struct.unpack_from("<H", data, offset + 6)[0]
        if tries:
            cursor = offset + 16 + size * 2 + (size % 2) * 2 + tries * 8
            handlers, cursor = uleb(data, cursor)
            for _ in range(handlers):
                value, shift = 0, 0
                while True:
                    byte = data[cursor]
                    cursor += 1
                    value |= (byte & 127) << shift
                    shift += 7
                    if not byte & 128:
                        if byte & 64:
                            value -= 1 << shift
                        break
                for _ in range(abs(value)):
                    type_index, cursor = uleb(data, cursor)
                    refs[0].add(types[type_index])
                    _, cursor = uleb(data, cursor)
                if value <= 0:
                    _, cursor = uleb(data, cursor)

    return code, array

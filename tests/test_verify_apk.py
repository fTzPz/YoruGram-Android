import runpy
import struct
import tempfile
import unittest
import warnings
import zipfile
from pathlib import Path


verify_native_libraries = runpy.run_path(
    str(Path(__file__).with_name('verify-apk.py')),
)['verify_native_libraries']

ELF_HEADERS = {
    'arm64-v8a': (2, 183),
    'armeabi-v7a': (1, 40),
    'x86': (1, 3),
    'x86_64': (2, 62),
}
REQUIRED_LIBRARIES = ('libtmessages.49.so', 'libtwidget.so', 'libwg-go.so')


def elf_header(abi, object_type=3, align=None, offset=0, vaddr=0, kind=1):
    elf_class, machine = ELF_HEADERS[abi]
    align = align if align is not None else (16384 if elf_class == 2 else 4096)
    header_size, ph_size = (64, 56) if elf_class == 2 else (52, 32)
    header = bytearray(header_size)
    struct.pack_into('<4sBBB9xHH', header, 0, b'\x7fELF', elf_class, 1, 1, object_type, machine)
    if elf_class == 2:
        struct.pack_into('<Q', header, 32, header_size)
        struct.pack_into('<HHH', header, 52, header_size, ph_size, 1)
        ph = struct.pack('<IIQQQQQQ', kind, 5, offset, vaddr, 0, 0, 0, align)
    else:
        struct.pack_into('<I', header, 28, header_size)
        struct.pack_into('<HHH', header, 40, header_size, ph_size, 1)
        ph = struct.pack('<IIIIIIII', kind, offset, vaddr, 0, 0, 0, 5, align)
    return bytes(header) + ph


def native_entries(abis):
    return {
        f'lib/{abi}/{name}': elf_header(abi)
        for abi in abis
        for name in REQUIRED_LIBRARIES
    }


class VerifyNativeLibrariesTest(unittest.TestCase):
    def setUp(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        self.apk = Path(directory) / 'native-abi-fixture.zip'

    def write_entries(self, entries):
        with zipfile.ZipFile(self.apk, 'w') as archive:
            for path, data in entries.items():
                archive.writestr(path, data)

    def test_specific_release_targets(self):
        for abi in ELF_HEADERS:
            self.write_entries(native_entries([abi]))
            self.assertEqual(verify_native_libraries(self.apk, "standalone", abi), [abi])
            for wrong in (set(ELF_HEADERS) - {abi}) | {"universal","unknown"}:
                with self.assertRaises(ValueError):
                    verify_native_libraries(self.apk, "standalone", wrong)
        self.write_entries(native_entries(["x86"]))
        with self.assertRaises(ValueError):
            verify_native_libraries(self.apk, "pilot", "x86")

    def test_exact_abis_per_variant(self):
        self.write_entries(native_entries(ELF_HEADERS))
        for variant in ('debug', 'standalone'):
            with self.subTest(variant=variant):
                self.assertEqual(verify_native_libraries(self.apk, variant), sorted(ELF_HEADERS))
        with self.assertRaisesRegex(ValueError, 'pilot requires exactly'):
            verify_native_libraries(self.apk, 'pilot')
        self.write_entries(native_entries(['arm64-v8a']))
        self.assertEqual(verify_native_libraries(self.apk, 'pilot'), ['arm64-v8a'])
        for variant in ('debug', 'standalone'):
            with self.subTest(variant=variant), self.assertRaisesRegex(ValueError, 'requires exactly'):
                verify_native_libraries(self.apk, variant)

    def test_requires_wireguard_for_every_abi(self):
        entries = native_entries(ELF_HEADERS)
        del entries['lib/x86/libwg-go.so']
        self.write_entries(entries)
        with self.assertRaisesRegex(ValueError, 'Missing native libraries for x86: libwg-go.so'):
            verify_native_libraries(self.apk, 'standalone')

    def test_checks_native_library_headers(self):
        entries = native_entries(ELF_HEADERS)
        path = 'lib/x86_64/libextra.so'
        for header in (elf_header('x86'), elf_header('x86_64', object_type=2), b'invalid'):
            with self.subTest(header=header):
                self.write_entries({**entries, path: header})
                with self.assertRaisesRegex(ValueError, f'Invalid ELF architecture or type for {path}'):
                    verify_native_libraries(self.apk, 'debug')

    def test_rejects_bad_elf_load_segments(self):
        entries = native_entries(ELF_HEADERS)
        for abi, fixture in (
                ('arm64-v8a', elf_header('arm64-v8a', align=4096)),
                ('x86_64', elf_header('x86_64', align=24576)),
                ('arm64-v8a', elf_header('arm64-v8a', vaddr=1)),
                ('armeabi-v7a', elf_header('armeabi-v7a', align=1024)),
                ('x86', elf_header('x86', kind=4)),
                ('x86_64', elf_header('x86_64')[:-1]),
                ('x86_64', elf_header('x86_64', offset=16384))):
            with self.subTest(abi=abi, fixture=fixture):
                self.write_entries({**entries, f'lib/{abi}/libextra.so': fixture})
                with self.assertRaisesRegex(ValueError, 'ELF (LOAD|program|header)'):
                    verify_native_libraries(self.apk, 'debug')

    def test_rejects_duplicate_library_paths(self):
        self.write_entries(native_entries(['arm64-v8a']))
        path = 'lib/arm64-v8a/libwg-go.so'
        with warnings.catch_warnings(), zipfile.ZipFile(self.apk, 'a') as archive:
            warnings.filterwarnings('ignore', message='Duplicate name:', category=UserWarning)
            archive.writestr(path, elf_header('arm64-v8a'))
        with self.assertRaisesRegex(ValueError, f'Duplicate native library: {path}'):
            verify_native_libraries(self.apk, 'pilot')

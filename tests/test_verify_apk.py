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


def elf_header(abi, object_type=3):
    elf_class, machine = ELF_HEADERS[abi]
    return struct.pack('<4sBBB9xHH', b'\x7fELF', elf_class, 1, 1, object_type, machine)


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

    def test_rejects_duplicate_library_paths(self):
        self.write_entries(native_entries(['arm64-v8a']))
        path = 'lib/arm64-v8a/libwg-go.so'
        with warnings.catch_warnings(), zipfile.ZipFile(self.apk, 'a') as archive:
            warnings.filterwarnings('ignore', message='Duplicate name:', category=UserWarning)
            archive.writestr(path, elf_header('arm64-v8a'))
        with self.assertRaisesRegex(ValueError, f'Duplicate native library: {path}'):
            verify_native_libraries(self.apk, 'pilot')

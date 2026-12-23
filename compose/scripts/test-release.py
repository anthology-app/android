#!/usr/bin/env python3
"""Isolated checks for release identity, monotonic versions and credential boundaries."""
import importlib.util
from pathlib import Path
import unittest
import struct
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('publisher', Path(__file__).with_name('ci-release.py'))
publisher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publisher)
signing_spec = importlib.util.spec_from_file_location('signing', Path(__file__).with_name('release.py'))
signing = importlib.util.module_from_spec(signing_spec)
signing_spec.loader.exec_module(signing)


def elf_fixture(abi, alignment, file_offset=0, virtual=0):
    wide = abi != 'armeabi-v7a'
    header, stride = (64, 56) if wide else (52, 32)
    data = bytearray(header + stride)
    data[:6] = b'\x7fELF' + bytes((2 if wide else 1, 1))
    struct.pack_into('<H', data, 18, {'arm64-v8a': 183, 'armeabi-v7a': 40, 'x86_64': 62}[abi])
    struct.pack_into('<Q' if wide else '<I', data, 32 if wide else 28, header)
    struct.pack_into('<HH', data, 54 if wide else 42, stride, 1)
    struct.pack_into('<I', data, header, 1)
    struct.pack_into('<QQ' if wide else '<II', data, header + (8 if wide else 4), file_offset, virtual)
    struct.pack_into('<Q' if wide else '<I', data, header + (48 if wide else 28), alignment)
    return data


class ReleaseTests(unittest.TestCase):
    prior = {'applicationId': 'com.vysp3r.anthology', 'certificateSha256': 'a' * 64,
             'version': '0.1.9', 'versionCode': 9}

    def test_certificate_reports_support_old_and_scheme_specific_formats(self):
        for report in ('Signer #1 certificate SHA-256 digest: ' + 'a' * 64,
                       '\n'.join(f'{scheme} Signer: certificate SHA-256 digest: ' + 'A' * 64
                                 for scheme in ('V2', 'V3.0', 'V3.1'))):
            with self.subTest(report=report), patch.object(signing, 'run', return_value=report):
                self.assertEqual(signing.certificates(Path('synthetic.apk')), ['a' * 64])

    def test_different_signing_certificates_remain_distinct(self):
        report = '\n'.join(f'Signer #{i} certificate SHA-256 digest: ' + value * 64
                           for i, value in enumerate(('a', 'b'), 1))
        with patch.object(signing, 'run', return_value=report):
            self.assertEqual(signing.certificates(Path('synthetic.apk')), ['a' * 64, 'b' * 64])

    def test_public_key_hash_is_not_a_certificate_hash(self):
        report = 'V3.0 Signer: public key SHA-256 digest: ' + 'a' * 64
        with patch.object(signing, 'run', return_value=report), self.assertRaises(RuntimeError):
            signing.certificates(Path('synthetic.apk'))

    def test_64bit_libraries_require_16k_load_alignment(self):
        for abi in ('arm64-v8a', 'x86_64'):
            for alignment in (16384, 65536):
                with self.subTest(abi=abi, alignment=alignment):
                    signing.verify_elf_alignment(elf_fixture(abi, alignment), abi)
            for alignment in (0, 4096, 8192, 24576):
                with self.subTest(abi=abi, alignment=alignment), self.assertRaises(RuntimeError):
                    signing.verify_elf_alignment(elf_fixture(abi, alignment), abi)

    def test_armv7_retains_4k_compatibility(self):
        for alignment in (4096, 16384, 65536):
            signing.verify_elf_alignment(elf_fixture('armeabi-v7a', alignment), 'armeabi-v7a')
        for alignment in (0, 1024, 2048, 6144):
            with self.subTest(alignment=alignment), self.assertRaises(RuntimeError):
                signing.verify_elf_alignment(elf_fixture('armeabi-v7a', alignment), 'armeabi-v7a')

    def test_native_abi_must_match_elf_class_and_machine(self):
        for actual, advertised in (('armeabi-v7a', 'arm64-v8a'), ('arm64-v8a', 'x86_64'),
                                   ('x86_64', 'arm64-v8a'), ('arm64-v8a', 'armeabi-v7a')):
            with self.subTest(actual=actual, advertised=advertised), self.assertRaises(RuntimeError):
                signing.verify_elf_alignment(elf_fixture(actual, 16384), advertised)
        with self.assertRaises(RuntimeError):
            signing.verify_elf_alignment(elf_fixture('armeabi-v7a', 4096), 'unsupported')

    def test_load_offsets_remain_congruent_for_every_abi(self):
        for abi, alignment in (('armeabi-v7a', 4096), ('arm64-v8a', 16384), ('x86_64', 16384)):
            signing.verify_elf_alignment(elf_fixture(abi, alignment, 128, alignment + 128), abi)
            with self.subTest(abi=abi), self.assertRaises(RuntimeError):
                signing.verify_elf_alignment(elf_fixture(abi, alignment, 128, alignment + 256), abi)

    def test_truncated_or_missing_native_load_headers_are_rejected(self):
        for abi in ('armeabi-v7a', 'arm64-v8a', 'x86_64'):
            data = elf_fixture(abi, 16384)
            for truncated in (data[:16], data[:40], data[:-1]):
                with self.subTest(abi=abi, length=len(truncated)), self.assertRaises(RuntimeError):
                    signing.verify_elf_alignment(truncated, abi)
            struct.pack_into('<I', data, 52 if abi == 'armeabi-v7a' else 64, 0)
            with self.assertRaises(RuntimeError):
                signing.verify_elf_alignment(data, abi)

    def test_numeric_versions_accept_minor_rollover(self):
        publisher.check_successor({**self.prior, 'version': '0.2.0', 'versionCode': 10}, self.prior)

    def test_reject_downgrade_in_either_android_or_display_version(self):
        for change in ({'version': '0.1.8', 'versionCode': 10}, {'version': '0.2.0', 'versionCode': 9}):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                publisher.check_successor({**self.prior, **change}, self.prior)

    def test_identity_and_signer_cannot_change_on_the_release_channel(self):
        for change in ({'applicationId': 'net.glasshaven.app'}, {'certificateSha256': 'b' * 64}):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                publisher.check_successor({**self.prior, 'version': '0.2.0', 'versionCode': 10, **change}, self.prior)

if __name__ == '__main__':
    unittest.main()

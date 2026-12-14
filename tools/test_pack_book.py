import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class PackBookTest(unittest.TestCase):
    def test_add_and_update_preserve_other_books(self):
        with tempfile.TemporaryDirectory() as d:
            index = Path(d) / 'index.json'
            first = {'id': 'weicheng', 'version': 3, 'notes': '保留这条记录'}
            index.write_text(json.dumps({'books': [first]}), encoding='utf-8')
            for version in (1, 2):
                subprocess.run([sys.executable, ROOT / 'tools/pack_book.py',
                                ROOT / 'android/app/src/main/assets/books/zhigeniao.json',
                                Path(d) / f'zhigeniao-v{version}.szr.txt', '--compress',
                                '--version', str(version), '--index', index], check=True)
                books = json.loads(index.read_text(encoding='utf-8'))['books']
                self.assertEqual(books[0], first)
                self.assertEqual(len(books), 2)
                self.assertEqual((books[1]['id'], books[1]['version']), ('zhigeniao', version))

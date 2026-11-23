import random
import tempfile
import unittest
from pathlib import Path

from datagen import texts


class OfflineTextsTest(unittest.TestCase):
    def test_series_titles_are_unique_and_genres_rotate(self):
        rows = texts.offline_series_texts(random.Random(1), 1000)
        self.assertEqual(len({r["title"] for r in rows}), 1000)
        self.assertEqual({r["genre"] for r in rows}, set(texts.GENRES))

    def test_josa_follows_final_consonant(self):
        self.assertEqual(texts.josa("하윤", "은", "는"), "하윤은")
        self.assertEqual(texts.josa("도하", "은", "는"), "도하는")

    def test_clean_removes_tabs_and_newlines(self):
        self.assertEqual(texts.clean("a\tb\nc\r\n  d"), "a b c d")


class StoredTextsTest(unittest.TestCase):
    def test_stored_texts_come_first_and_templates_fill_the_rest(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "series.jsonl"
            texts.append_jsonl(path, [{"genre": "로맨스", "title": "저장된 제목", "synopsis": "소개"}])
            rows, source = texts.load_series_texts(random.Random(1), 3, path)
        self.assertEqual(rows[0]["title"], "저장된 제목")
        self.assertEqual(source, {"stored": 1, "template": 2})
        self.assertNotIn("저장된 제목", [r["title"] for r in rows[1:]])


    def test_small_scale_gets_every_genre_from_stored_texts(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "series.jsonl"
            texts.append_jsonl(path, [{"genre": g, "title": f"{g} {i}", "synopsis": "소개"}
                                      for g in texts.GENRES for i in range(5)])
            rows, _ = texts.load_series_texts(random.Random(1), len(texts.GENRES), path)
        self.assertEqual([r["genre"] for r in rows], texts.GENRES)


if __name__ == "__main__":
    unittest.main()

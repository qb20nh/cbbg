"""Regression tests for reviewed evidence from an earlier draft."""
import copy
import unittest

from publication_reuse import require_match


class PublicationReuseTest(unittest.TestCase):
    def setUp(self):
        self.record = {'id': 'example', 'artifact': {'sha256': 'a' * 64},
                       'client_tests': {k: {'sha256': 'b' * 64} for k in (
                           'runtime_lock', 'contract', 'catalog', 'dependency_lock',
                           'ordinary_metadata', 'drivers', 'test_dependencies')}}

    def test_unchanged_inputs(self):
        require_match(self.record, copy.deepcopy(self.record))

    def test_changed_jar_or_runtime_rejected(self):
        for field in ('artifact', 'contract', 'catalog', 'runtime_lock', 'dependency_lock',
                      'ordinary_metadata', 'drivers', 'test_dependencies'):
            changed = copy.deepcopy(self.record)
            (changed if field == 'artifact' else changed['client_tests'])[field]['sha256'] = 'c' * 64
            with self.subTest(field=field), self.assertRaises(ValueError):
                require_match(self.record, changed)

    def test_review_is_bound_to_both_driver_sets_and_graphs(self):
        changed = copy.deepcopy(self.record)
        review = {'test_changes': {}}
        for field in ('drivers', 'test_dependencies'):
            changed['client_tests'][field]['sha256'] = 'd' * 64
            review['test_changes'][field] = [self.record['client_tests'][field], {'sha256': 'd' * 64}]
        require_match(self.record, changed, review)
        for field in ('drivers', 'test_dependencies', 'runtime_lock', 'contract', 'dependency_lock'):
            altered = copy.deepcopy(changed)
            altered['client_tests'][field]['sha256'] = 'e' * 64
            with self.subTest(field=field), self.assertRaises(ValueError):
                require_match(self.record, altered, review)
        changed['artifact']['sha256'] = 'e' * 64
        with self.assertRaises(ValueError):
            require_match(self.record, changed, review)

import unittest

from conk_betweenness import centrality_scores


def diamond(second_branch_cost=1):
    def edge(id_, origin, destination, cost):
        return {"source_id": origin, "target_id": destination, "weight": cost, "label": {"id": id_}}

    return {
        "directed": True,
        "nodes": [{"id": id_} for id_ in (1, 2, 3, 4)],
        "edges": [
            edge(11, 1, 2, 1), edge(12, 2, 4, 1),
            edge(13, 1, 3, second_branch_cost), edge(14, 3, 4, second_branch_cost),
        ],
    }


class BetweennessTest(unittest.TestCase):
    def test_equal_shortest_paths_share_directed_intermediation(self):
        scores = centrality_scores(diamond(), 4, 413)
        self.assertEqual(scores["nodes"], {1: 0.0, 2: 2.0, 3: 2.0, 4: 0.0})
        self.assertEqual(scores["links"], {11: 1.0, 12: 1.0, 13: 1.0, 14: 1.0})

    def test_positive_edge_cost_controls_the_shortest_path(self):
        scores = centrality_scores(diamond(second_branch_cost=2), 8, 413)
        self.assertEqual(scores["nodes"], {1: 0.0, 2: 4.0, 3: 0.0, 4: 0.0})
        self.assertEqual(scores["sampledOrigins"], 4)
        self.assertGreater(scores["links"][11], scores["links"][13])

    def test_origin_sampling_is_reproducible(self):
        self.assertEqual(centrality_scores(diamond(), 2, 413), centrality_scores(diamond(), 2, 413))
        with self.assertRaises(ValueError):
            centrality_scores(diamond(), 0, 413)


if __name__ == "__main__":
    unittest.main()

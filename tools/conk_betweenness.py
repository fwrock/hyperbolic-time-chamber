#!/usr/bin/env python3
"""Export an HTC CONK score file from a directed city_map.json (requires NetworkX)."""

import argparse
import hashlib
import json
import math
import random
from pathlib import Path

import networkx as nx


def relative_to_mean(scores):
    mean = sum(scores.values()) / len(scores) if scores else 0
    return {key: value / mean if mean else 0.0 for key, value in scores.items()}


def centrality_scores(city_map, samples, seed):
    if samples <= 0:
        raise ValueError("the number of sampled origins must be positive")
    if city_map.get("directed") is not True:
        raise ValueError("CONK betweenness expects a directed HTC city graph")

    graph = nx.DiGraph()
    vertices = sorted(int(node["id"]) for node in city_map["nodes"])
    if not vertices or len(set(vertices)) != len(vertices):
        raise ValueError("the city graph must contain uniquely identified nodes")
    graph.add_nodes_from(vertices)
    link_ids = {}
    seen_ids = set(vertices)
    for edge in city_map["edges"]:
        origin, destination = int(edge["source_id"]), int(edge["target_id"])
        if origin == destination:
            continue
        link_id = int(edge["label"]["id"])
        cost = float(edge["weight"])
        if (origin not in graph or destination not in graph or
                graph.has_edge(origin, destination) or link_id in seen_ids):
            raise ValueError(f"invalid or duplicate directed link {link_id} ({origin}, {destination})")
        if not math.isfinite(cost) or cost <= 0:
            raise ValueError(f"link {link_id} must have a finite positive graph weight")
        seen_ids.add(link_id)
        link_ids[origin, destination] = link_id
        graph.add_edge(origin, destination, cost=cost)

    count = min(samples, len(vertices))
    sources = vertices if count == len(vertices) else random.Random(seed).sample(vertices, count)
    nodes = nx.betweenness_centrality_subset(graph, sources, vertices, weight="cost")
    links = nx.edge_betweenness_centrality_subset(graph, sources, vertices, weight="cost")
    return {
        "format": "htc-conk-betweenness-v1",
        "normalization": "mean-per-kind",
        "algorithm": "directed-weighted-shortest-paths",
        "sampledOrigins": count,
        "graphNodes": len(vertices),
        "seed": seed,
        "nodes": relative_to_mean(nodes),
        "links": relative_to_mean({link_ids[edge]: score for edge, score in links.items()}),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--city-map", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--samples", type=int, default=32, help="sampled origins, capped by the number of nodes")
    parser.add_argument("--seed", type=int, default=413)
    args = parser.parse_args()

    try:
        contents = args.city_map.read_bytes()
        scores = centrality_scores(json.loads(contents), args.samples, args.seed)
        scores["graphSha256"] = hashlib.sha256(contents).hexdigest()
        serialized = json.dumps(scores, allow_nan=False, sort_keys=True, indent=2) + "\n"
        with args.output.open("x", encoding="utf-8") as output:
            output.write(serialized)
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()

---
key: embeddings
topic: phase-1
title: Embeddings basics
source: https://developers.openai.com/api/docs/guides/embeddings
---
# Embeddings basics

An **embedding** is a fixed-length list of numbers that represents the meaning of a piece of text. An embedding model maps texts with similar meaning to vectors that point in similar directions, so "How do I return a damaged item?" and "Prekė atkeliavo sugadinta, noriu grąžinti" can end up close together even though they share no words. That makes embeddings the workhorse for semantic search, retrieval for RAG, deduplication, clustering and simple classification.

An embedding call is cheap compared with a generation call: you send text, you get a vector, nothing is generated token by token.

## Measuring similarity

The standard measure is **cosine similarity**: the cosine of the angle between two vectors, from −1 to 1, higher meaning more similar. If the vectors are normalized to length 1 — OpenAI's embeddings are, by default — cosine similarity is simply the **dot product**, and ranking by cosine or by Euclidean distance gives the same order.

```python
import math


def cosine(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b, strict=True))
    norm = math.sqrt(sum(x * x for x in a)) * math.sqrt(sum(y * y for y in b))
    return dot / norm


print(round(cosine([1.0, 0.0], [0.7, 0.7]), 3))  # 0.707: 45 degrees apart
```

Scores are only comparable within one model. A similarity of 0.8 can mean "near duplicate" for one model and "same topic" for another, so tune any threshold on your own data.

## Same model, same space

Every embedding model defines its own vector space. Vectors from two different models — or two versions of one model — cannot be compared, even if they have the same number of dimensions. Store the model name with every vector, embed queries with the same model as the documents, and plan a full re-embedding when you switch models.

Some providers also ask whether an input is a **query** or a **document** (an input-type or task-type parameter), because short questions and long passages are embedded slightly differently for better retrieval. Use it consistently when it exists.

## Dimensions and storage

Vectors typically have hundreds to a few thousand dimensions; OpenAI's current models default to 1,536 or 3,072 (as of late 2026), and their `dimensions` parameter returns a shorter vector that keeps most of the quality. Size matters at scale: one 1,536-dimension vector of 4-byte floats is about 6 KB, so 100,000 chunks need about 600 MB before any index.

## Chunking

Embedding a whole 30-page document into one vector averages away the details; a question about one clause then matches poorly. Split documents into chunks of a few hundred tokens along natural boundaries (sections, paragraphs), often with a small overlap, and embed each chunk with a reference to its source. Each model also has a maximum input length per text.

## Storing and searching in Postgres

With the pgvector extension, Postgres stores vectors and searches them with an approximate nearest-neighbour index such as HNSW:

```sql
CREATE TABLE chunks (
    id bigserial PRIMARY KEY,
    doc_id uuid NOT NULL,
    body text NOT NULL,
    embedding vector(1536) NOT NULL
);
CREATE INDEX ON chunks USING hnsw (embedding vector_cosine_ops);

-- <=> is cosine distance (1 - cosine similarity); smaller is closer
SELECT id, body FROM chunks ORDER BY embedding <=> :query_embedding LIMIT 5;
```

## What embeddings are bad at

Embeddings capture topical similarity, not truth or exactness. They can rank "the invoice was paid" close to "the invoice was not paid", and they handle exact identifiers poorly: an order number, a VAT code or a part number has little "meaning" to embed. Production search therefore often combines vector search with keyword search (**hybrid search**) and sometimes re-ranks the top results with a stronger model.

## Key points

- An embedding is a vector representing meaning; similar texts get nearby vectors.
- Use cosine similarity; for unit-length vectors it equals the dot product.
- Vectors from different models are not comparable: store the model name and re-embed on a switch.
- Chunk long documents; one vector per long text blurs specific details.
- Exact identifiers and negation are weak spots: combine with keyword search.

<!-- cards -->

### recall unit-cosine
Q: For unit-length embedding vectors, cosine similarity equals what?
A: Their dot product
Why: OpenAI's embeddings are normalized to length 1 by default.

### recall mixing-models
Q: Can you compare vectors produced by two different embedding models?
A: No; each model has its own vector space
Why: Store the model name per vector and re-embed everything when switching.

### mcq vector-storage
Q: Roughly how much storage do 100,000 float32 embeddings of 1,536 dimensions need (before indexing)?
- [x] About 600 MB
- [ ] About 6 MB
- [ ] About 60 GB
- [ ] About 150 KB
Why: 1,536 × 4 bytes ≈ 6 KB per vector; × 100,000 ≈ 614 MB.

### recall why-chunk
Q: Why split long documents into chunks before embedding them?
A: One vector for a long text blurs specific details
Why: Chunks of a few hundred tokens let a question match the passage that answers it.

### recall pgvector-cosine
Q: Which pgvector operator gives cosine distance?
A: <=>
Why: <-> is Euclidean (L2) distance and <#> is negative inner product.

### recall hybrid-search
Q: Why combine embedding search with keyword search?
A: Exact identifiers match poorly by meaning
Why: Order numbers, VAT codes or part numbers need exact matching (hybrid search).

### explain why-embeddings
Q: Explain, as to a colleague, how embeddings find similar texts and where they fall short.
A: An embedding is a vector of meaning, similar texts land close together; compare with cosine similarity; vectors from different models are not comparable, so store the model name; chunk long documents; exact identifiers and negation are weak, so add keyword search.

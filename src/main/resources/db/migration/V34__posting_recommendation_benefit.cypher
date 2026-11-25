MATCH (p:Posting)
WHERE p.createdAt IS NOT NULL AND p.recommendationOrder IS NOT NULL
SET p.recommendationBenefit = p.recommendationOrder - p.createdAt;
MATCH (ch:CachePopularPostings)
DELETE ch;

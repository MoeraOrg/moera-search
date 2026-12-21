MATCH (e:Posting|Comment)
WHERE e.documentId IS NOT NULL AND e.body IS NOT NULL
SET e:PendingLanguage;

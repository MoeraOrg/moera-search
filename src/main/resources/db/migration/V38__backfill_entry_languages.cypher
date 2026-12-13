MATCH (e:Posting|Comment)
WHERE e.body IS NOT NULL AND e.language IS NULL
SET e:PendingLanguage;

MATCH (actor:MoeraNode)<-[:DONE_BY]-(f:Favor)-[:CAUSED_BY]->(link:Reference)
MATCH (actor)<-[:OWNER]-(:Posting)<-[:REFERRED_IN]-(link)-[:REFERS]->(:Posting)-[:SOURCE]->(destination:MoeraNode)
WITH f, destination, split(actor.name, '_') AS authorName
WHERE destination.name = authorName[0] + '_' + toString(coalesce(toInteger(authorName[1]), 0))
DETACH DELETE f;

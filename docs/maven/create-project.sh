mvn archetype:generate
-DarchetypeGroupId=cn.bugstack.ai
-DarchetypeArtifactId=huassh-server-archetype
-DarchetypeVersion=1.0
-X -DarchetypeCatalog=local

mvn archetype:generate -X -DarchetypeCatalog=local

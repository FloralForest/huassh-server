base_url="${AI_API_BASE_URL:-https://apis.itedus.cn}"
curl "${base_url%/}/v1/chat/completions" -H "Content-Type: application/json" -H "Authorization: Bearer ${AI_API_KEY:?Set AI_API_KEY}" -d '{
  "model": "gpt-4o",
  "messages": [
    {
      "role": "user",
      "content": "1+1"
    }
  ]
}'

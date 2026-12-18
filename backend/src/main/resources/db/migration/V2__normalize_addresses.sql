-- 지갑 주소를 소문자로 통일한다. 조회가 lower(컬럼) 없이 인덱스를 쓰기 위한 전제다.
-- 노드가 주는 주소는 원래 소문자라 대부분의 행은 바뀌지 않는다. 대문자 표식 값 CONTRACT_CREATION 은 그대로 둔다.
UPDATE public.transactions SET from_address = lower(from_address)
 WHERE from_address <> lower(from_address) AND from_address <> 'CONTRACT_CREATION';
UPDATE public.transactions SET to_address = lower(to_address)
 WHERE to_address <> lower(to_address) AND to_address <> 'CONTRACT_CREATION';
UPDATE public.transactions SET contract_address = lower(contract_address)
 WHERE contract_address IS NOT NULL AND contract_address <> lower(contract_address);
UPDATE public.detection_events SET wallet_address = lower(wallet_address)
 WHERE wallet_address <> lower(wallet_address) AND wallet_address <> 'CONTRACT_CREATION';

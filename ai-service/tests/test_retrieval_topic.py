"""Independent relevance regressions: a real source must cover the current topic."""
import json
import pytest


@pytest.mark.parametrize("question", [
    "R4K947139 校园合成知识查验",
    "QX91584 校园合成知识查验",
    "校园合成知识查验",
    "校园知识查验规范",
    "校园二手交易平台的量子纠缠退相干规范",
    "毕业季专场的量子蜂巢超导矿石制造规范",
    "校园交易 ZXQX84723 的紫晶虫孵化流程",
    "宿舍宇宙时空知识交易规则",
    "校园知识规则",
    "校园二手知识 QZX66432",
    "校园毕业季机器人零件制造流程",
    "怎么申请校园量子纠缠知识考核",
])
def test_unrelated_topic_never_gets_generic_reference(client, question):
    answer = client.post('/ai/chat', json={'question': question}).json()
    assert answer['refused'] is True and answer['sources'] == [], answer
    events = [
        json.loads(line[5:]) for line in
        client.post('/ai/chat/stream', json={'question': question}).text.splitlines()
        if line.startswith('data:')
    ]
    assert events[-1]['event'] == 'done'
    assert events[-1]['refused'] is True and events[-1]['sources'] == []


@pytest.mark.parametrize("question,expected", [
    ("毕业季专场交易规则是什么", {"C004"}),
    ("毕业季专场规则", {"C004"}),
    ("怎么退款", {"F003", "G005", "R005"}),
    ("退款", {"F003", "G005", "R005"}),
    ("校园卡可以卖吗", {"C009"}),
    ("发布的规范是什么", {"R009"}),
    ("怎么发布闲置", {"F007"}),
    ("中区在哪面交", {"C007"}),
    ("教材一般多少钱", {"P003"}),
    ("实名认证", {"G007", "R008"}),
    ("怎么联系卖家", {"G003"}),
    ("怎么注销账号", {"F018"}),
    ("高数", {"P003"}),
    ("线代", {"P003"}),
    ("大英", {"P003"}),
    ("同楼拼单", {"F014", "C011", "G009", "G010", "R011"}),
    ("夜间面交", {"C002", "C001"}),
    ("在哪面交比较安全", {"C001", "C002"}),
    ("饭卡可以转让吗", {"C009"}),
    ("学号格式通过就算实名了吗", {"G007", "R008"}),
    ("毕业卖什么", {"C004"}),
    ("宿舍清仓怎么卖", {"C004"}),
    ("怎么搜商品没有结果", {"F016", "G002"}),
    ("求购", {"F012", "G011", "R011"}),
])
def test_short_and_domain_queries_still_have_real_topic_sources(client, question, expected):
    answer = client.post('/ai/chat', json={'question': question}).json()
    assert not answer['refused'], answer
    assert expected & {source['id'] for source in answer['sources']}, answer


def test_explicit_topic_cannot_be_displaced_by_history(client):
    history = [{'role': 'user', 'content': '毕业季专场交易规则是什么'},
               {'role': 'assistant', 'content': '毕业季交易规则'}]
    answer = client.post('/ai/chat', json={
        'question': '那量子蜂巢幽灵矿石呢', 'history': history,
    }).json()
    assert answer['refused'] and not answer['sources'], answer
    known = client.post('/ai/chat', json={
        'question': '那大英呢',
        'history': [{'role': 'user', 'content': '线代教材多少钱'},
                    {'role': 'assistant', 'content': '20-45元'}],
    }).json()
    assert not known['refused'] and 'P003' in {s['id'] for s in known['sources']}, known


def test_live_kb_identity_source_must_disappear_on_delete(client):
    doc_id = 'QAR4947139'
    title = 'R4K947139 校园合成知识查验'
    entry = {
        'id': doc_id, 'shard': 'faq', 'title': title,
        'content': '合成知识标记 ALPHA947139：这是用于验证知识检索的一条测试数据。',
        'tags': ['合成知识'], 'source': '测试',
    }
    endpoint = '/ai/ops/kb/entries'
    question = {'question': title}
    before = client.get('/ai/ops/stats/summary').json()['data']['refused']
    assert client.post(endpoint, json=entry, headers={'X-Operator':'7'}).status_code == 200
    try:
        answer = client.post('/ai/chat', json=question).json()
        assert not answer['refused'] and 'ALPHA947139' in answer['answer']
        assert doc_id in {s['id'] for s in answer['sources']}
        # Exact identifier is a legitimate topic; partial or extra unknown
        # identifiers cannot borrow authority from that entry.
        direct_id = client.post('/ai/chat', json={'question': doc_id}).json()
        assert not direct_id['refused'] and {s['id'] for s in direct_id['sources']} == {doc_id}
        for wrong in ('R4K94713 校园合成知识查验', title + ' ZXQ-84937'):
            bad = client.post('/ai/chat', json={'question': wrong}).json()
            assert bad['refused'] and bad['sources'] == []
        updated = {**entry, 'content': entry['content'].replace('ALPHA947139','BETA947139')}
        assert client.put(f'{endpoint}/{doc_id}', json=updated, headers={'X-Operator':'7'}).status_code == 200
        answer = client.post('/ai/chat', json=question).json()
        assert 'BETA947139' in answer['answer'] and 'ALPHA947139' not in answer['answer']
        assert doc_id in {s['id'] for s in answer['sources']}
    finally:
        assert client.delete(f'{endpoint}/{doc_id}', headers={'X-Operator':'7'}).status_code == 200
    after = client.post('/ai/chat', json=question).json()
    assert after['refused'] and after['sources'] == []
    assert 'BETA947139' not in after['answer']
    latest = client.get('/ai/ops/stats/misses').json()['data'][0]
    assert latest['question'] == '其他问题' and title not in json.dumps(latest, ensure_ascii=False)
    assert client.get('/ai/ops/stats/summary').json()['data']['refused'] >= before + 1



def test_identifier_and_alias_tokens_are_exact():
    from app.bm25 import identifiers, tokenize
    from app.lexicon import normalize

    assert normalize('ＡＢＣ－１１１－ＸＹＺ') == 'ABC-111-XYZ'
    assert identifiers('ＡＢＣ－１１１－ＸＹＺ') == {'abc-111-xyz'}
    assert tokenize('ＡＢＣ－１１１－ＸＹＺ') == ['abc-111-xyz']
    assert tokenize('中区') == tokenize('中区宿舍')
    assert tokenize('大英') == tokenize('大学英语')
    assert tokenize('学号') == ['学号']


def test_true_vector_mode_uses_absolute_semantic_evidence_but_not_unknown_ids(monkeypatch):
    # Synthetic scores exercise selection logic only. A real embedding model is
    # not downloaded or called; its calibrated ramp remains independently tested.
    from app.bm25 import BM25Index
    from app.embedding import embedder
    from app.retrieval import HybridRetriever

    index = BM25Index()
    docs = {'Q-111': {'title': '教材价格', 'content': '教材参考价格 20 元', 'shard': 'reference'}}
    index.build([{'id': 'Q-111', 'text': 'Q-111 教材价格 教材参考价格 20 元'}])
    monkeypatch.setattr(embedder, 'mode', lambda: 'vector')
    retriever = HybridRetriever(index, docs, lambda *_: [{'id':'Q-111','score':.78}])
    hits, trace = retriever.search('旧课本花费多少')
    assert hits[0].id == 'Q-111' and hits[0].confidence >= .35
    assert trace['confidenceMode'] == 'vector-ramp'
    hits, _ = retriever.search('Q-112 教材价格')
    assert not hits
    hits, _ = retriever.search('Ｑ－１１１ 教材价格')
    assert hits[0].id == 'Q-111'

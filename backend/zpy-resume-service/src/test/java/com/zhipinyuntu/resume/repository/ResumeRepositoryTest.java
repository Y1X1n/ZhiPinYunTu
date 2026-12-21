package com.zhipinyuntu.resume.repository;

import com.mongodb.client.result.UpdateResult;
import com.zhipinyuntu.resume.domain.ResumeDocument;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ResumeRepository 单测（Mockito 隔离 MongoTemplate）：M4 新增查询条件校验——
 * 人才搜索仅查 {@code visibility=OPEN_TO_RECOMMEND}；设默认清空同用户 isDefault。
 */
@ExtendWith(MockitoExtension.class)
class ResumeRepositoryTest {

    @Mock
    private MongoTemplate mongoTemplate;

    private ResumeRepository repository;

    @BeforeEach
    void setUp() {
        repository = new ResumeRepository(mongoTemplate);
    }

    @Test
    void findOpenToRecommend_queriesOnlyOpenVisibility_sortedByUpdatedAtDesc() {
        ResumeDocument doc = new ResumeDocument();
        doc.setId("open-1");
        doc.setVisibility("OPEN_TO_RECOMMEND");
        when(mongoTemplate.find(any(Query.class), eq(ResumeDocument.class))).thenReturn(List.of(doc));

        List<ResumeDocument> result = repository.findOpenToRecommend();

        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(captor.capture(), eq(ResumeDocument.class));
        Query query = captor.getValue();
        assertThat(query.getQueryObject()).containsEntry("visibility", "OPEN_TO_RECOMMEND");
        assertThat(query.getQueryObject()).hasSize(1);
        Document sort = query.getSortObject();
        assertThat(sort.get("updatedAt")).isEqualTo(-1);
        assertThat(sort.get("_id")).isEqualTo(1);
        assertThat(result).containsExactly(doc);
    }

    @Test
    void findByIds_queriesInCriteriaOnceAndReturnsDocuments() {
        ResumeDocument doc = new ResumeDocument();
        doc.setId("a");
        doc.setVisibility("OPEN_TO_RECOMMEND");
        when(mongoTemplate.find(any(Query.class), eq(ResumeDocument.class))).thenReturn(List.of(doc));

        List<ResumeDocument> result = repository.findByIds(List.of("a", "b"));

        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(captor.capture(), eq(ResumeDocument.class));
        Query query = captor.getValue();
        assertThat(query.getQueryObject()).containsKey("_id");
        assertThat(query.getQueryObject().get("_id").toString()).contains("a", "b");
        assertThat(result).containsExactly(doc);
    }

    @Test
    void findByIds_nullOrEmpty_returnsEmptyWithoutQuerying() {
        assertThat(repository.findByIds(null)).isEmpty();
        assertThat(repository.findByIds(List.of())).isEmpty();
        verify(mongoTemplate, org.mockito.Mockito.never()).find(any(Query.class), eq(ResumeDocument.class));
    }

    @Test
    void clearDefaultFlag_setsIsDefaultFalseForAllResumesOfUser() {
        when(mongoTemplate.updateMulti(any(Query.class), any(Update.class), eq(ResumeDocument.class)))
                .thenReturn(UpdateResult.acknowledged(3L, 2L, null));

        long modified = repository.clearDefaultFlag(11L);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateMulti(queryCaptor.capture(), updateCaptor.capture(), eq(ResumeDocument.class));
        assertThat(queryCaptor.getValue().getQueryObject()).containsEntry("userId", 11L);
        Document updateObject = updateCaptor.getValue().getUpdateObject();
        Document set = (Document) updateObject.get("$set");
        assertThat(set).containsEntry("isDefault", false);
        assertThat(modified).isEqualTo(2L);
    }
}

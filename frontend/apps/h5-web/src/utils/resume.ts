import type {
  Resume,
  ResumeAttachment,
  ResumeBasic,
  ResumeEducation,
  ResumeExperience,
  ResumeIntent,
  ResumeParsed,
  ResumePayload,
  ResumeProject,
  WorkType,
} from '../api';
import { toText } from './format';

/** 读取简历主键：兼容后端返回 `id` 或 Mongo `_id` */
export function getResumeId(resume?: Resume | null): string {
  if (!resume) {
    return '';
  }
  const raw = resume.id ?? resume._id;
  if (raw === null || raw === undefined) {
    return '';
  }
  return String(raw);
}

/** 从简历列表中挑选默认简历（isDefault=true 优先，否则取第一份） */
export function pickDefaultResume(list: Resume[]): Resume | null {
  if (list.length === 0) {
    return null;
  }
  return list.find((item) => item.isDefault === true) ?? list[0] ?? null;
}

/** 是否为契约定义的工作类型枚举 */
export function isWorkType(value: unknown): value is WorkType {
  return value === 'FULL_TIME' || value === 'PART_TIME' || value === 'INTERN';
}

/** 任意值转数字；空值 / 非法数字 → null */
export function toNumberOrNull(value: unknown): number | null {
  if (typeof value === 'number') {
    return Number.isFinite(value) ? value : null;
  }
  if (typeof value === 'string' && value.trim() !== '') {
    const num = Number(value.trim());
    return Number.isFinite(num) ? num : null;
  }
  return null;
}

function cleanEducations(list?: ResumeEducation[] | null): ResumeEducation[] {
  return (list ?? [])
    .map((item) => ({
      school: toText(item.school),
      major: toText(item.major),
      degree: toText(item.degree),
      startDate: toText(item.startDate),
      endDate: toText(item.endDate),
    }))
    .filter((item) =>
      Boolean(item.school || item.major || item.degree || item.startDate || item.endDate),
    );
}

function cleanExperiences(list?: ResumeExperience[] | null): ResumeExperience[] {
  return (list ?? [])
    .map((item) => ({
      company: toText(item.company),
      title: toText(item.title),
      startDate: toText(item.startDate),
      endDate: toText(item.endDate),
      description: toText(item.description),
    }))
    .filter((item) =>
      Boolean(
        item.company || item.title || item.startDate || item.endDate || item.description,
      ),
    );
}

function cleanProjects(list?: ResumeProject[] | null): ResumeProject[] {
  return (list ?? [])
    .map((item) => ({
      name: toText(item.name),
      role: toText(item.role),
      startDate: toText(item.startDate),
      endDate: toText(item.endDate),
      description: toText(item.description),
    }))
    .filter((item) =>
      Boolean(item.name || item.role || item.startDate || item.endDate || item.description),
    );
}

function cleanSkills(list?: string[] | null): string[] {
  const result: string[] = [];
  for (const item of list ?? []) {
    const skill = toText(item);
    if (skill && !result.includes(skill)) {
      result.push(skill);
    }
  }
  return result;
}

/**
 * 简历文档 → 请求体（POST / PUT /api/resume/resumes）：
 * 仅保留除 `_id/id/userId/isDefault/createdAt/updatedAt` 外的字段；
 * 若已存在附件 / 最近诊断则一并带上，避免后端整文档覆盖时丢失。
 */
export function toResumePayload(source: Resume): ResumePayload {
  const basic = source.basic ?? {};
  const intent = source.intent ?? {};
  const workType = toText(intent.workType);
  const payload: ResumePayload = {
    basic: {
      name: toText(basic.name),
      phone: toText(basic.phone),
      email: toText(basic.email),
      gender: basic.gender ?? null,
      birthday: basic.birthday ?? null,
    },
    intent: {
      expectedCity: toText(intent.expectedCity),
      expectedCategory: toText(intent.expectedCategory),
      expectedSalaryMin: toNumberOrNull(intent.expectedSalaryMin),
      expectedSalaryMax: toNumberOrNull(intent.expectedSalaryMax),
      workType: workType ? (workType as WorkType) : null,
    },
    educations: cleanEducations(source.educations),
    experiences: cleanExperiences(source.experiences),
    projects: cleanProjects(source.projects),
    skills: cleanSkills(source.skills),
    selfEvaluation: toText(source.selfEvaluation),
  };
  if (source.attachment && toText(source.attachment.fileKey)) {
    payload.attachment = {
      fileKey: toText(source.attachment.fileKey),
      fileName: toText(source.attachment.fileName),
    };
  }
  if (source.lastDiagnosis) {
    payload.lastDiagnosis = source.lastDiagnosis;
    payload.diagnosedAt = source.diagnosedAt ?? null;
  }
  return payload;
}

/**
 * 将附件解析结果合并进当前简历（parsed 非空字段覆盖，空字段沿用已有简历），
 * 并记录本次附件 fileKey / fileName；返回合并后的简历文档（尚未落库）。
 */
export function mergeParsedIntoResume(
  parsed: ResumeParsed,
  base: Resume | null,
  attachment: ResumeAttachment,
): Resume {
  const baseBasic = base?.basic ?? {};
  const parsedBasic = parsed.basic ?? {};
  const mergedBasic: ResumeBasic = {
    name: toText(parsedBasic.name) || toText(baseBasic.name),
    phone: toText(parsedBasic.phone) || toText(baseBasic.phone),
    email: toText(parsedBasic.email) || toText(baseBasic.email),
    gender: toText(parsedBasic.gender) || toText(baseBasic.gender) || null,
    birthday: toText(parsedBasic.birthday) || toText(baseBasic.birthday) || null,
  };

  const baseIntent = base?.intent ?? {};
  const parsedIntent = parsed.intent ?? {};
  const parsedWorkType = toText(parsedIntent.workType);
  const baseWorkType = toText(baseIntent.workType);
  const mergedIntent: ResumeIntent = {
    expectedCity: toText(parsedIntent.expectedCity) || toText(baseIntent.expectedCity),
    expectedCategory:
      toText(parsedIntent.expectedCategory) || toText(baseIntent.expectedCategory),
    expectedSalaryMin:
      toNumberOrNull(parsedIntent.expectedSalaryMin) ?? toNumberOrNull(baseIntent.expectedSalaryMin),
    expectedSalaryMax:
      toNumberOrNull(parsedIntent.expectedSalaryMax) ?? toNumberOrNull(baseIntent.expectedSalaryMax),
    workType: parsedWorkType || baseWorkType || null,
  };

  const parsedEducations = cleanEducations(parsed.educations);
  const parsedExperiences = cleanExperiences(parsed.experiences);
  const parsedProjects = cleanProjects(parsed.projects);
  const parsedSkills = cleanSkills(parsed.skills);

  return {
    id: base?.id,
    _id: base?._id,
    isDefault: base?.isDefault,
    basic: mergedBasic,
    intent: mergedIntent,
    educations: parsedEducations.length > 0 ? parsedEducations : cleanEducations(base?.educations),
    experiences: parsedExperiences.length > 0 ? parsedExperiences : cleanExperiences(base?.experiences),
    projects: parsedProjects.length > 0 ? parsedProjects : cleanProjects(base?.projects),
    skills: parsedSkills.length > 0 ? parsedSkills : cleanSkills(base?.skills),
    selfEvaluation: toText(parsed.selfEvaluation) || toText(base?.selfEvaluation),
    attachment: {
      fileKey: toText(attachment.fileKey),
      fileName: toText(attachment.fileName),
    },
    lastDiagnosis: base?.lastDiagnosis ?? null,
    diagnosedAt: base?.diagnosedAt ?? null,
  };
}

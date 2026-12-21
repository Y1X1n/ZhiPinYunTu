/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** H5 应聘端站点 base URL（企业主页「在求职端查看」链接使用） */
  readonly VITE_H5_BASE_URL?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}

# ClipMind — Android MVP 0.7.0

Aplicativo Android independente, desenvolvido em Kotlin + Jetpack Compose.

## Funcionalidades implementadas
- Reconhecimento automático de links do YouTube (watch, youtu.be, shorts, embed e live).
- Consulta dos metadados públicos via oEmbed e exibição da miniatura do vídeo.
- Importação do arquivo original por seletor Android.
- Escolha de duração: 1, 5 ou 10 minutos.
- Exportação local do segmento inicial sem reencodificação, usando MediaExtractor + MediaMuxer.\n- Em Android 10 ou superior, publica o MP4 em Filmes/ClipMind, visível na galeria e no gerenciador de arquivos.\n- Notificação de conclusão com o nome e a pasta do arquivo.\n- Geração de uma capa JPEG a partir de um quadro real do vídeo, salva em Imagens/ClipMind.
- Preparação local do modelo Whisper tiny multilíngue quantizado (download inicial aproximado de 104 MB), armazenado no aparelho.
- Runtime sherpa-onnx Android integrado.
- Primeira rotina de transcrição local em português: decodificação da faixa de áudio do vídeo, reamostragem para 16 kHz e inferência Whisper em blocos de até 30 segundos.
- Exportação do texto transcrito em Documentos/ClipMind.
- Processamento em segundo plano com WorkManager e notificação.
- Sem cadastro, conta externa, chave de API ou assinatura.

## Limitação importante da entrada por link
O link identifica o vídeo e permite mostrar sua prévia, mas não fornece o fluxo de mídia para edição independente. A aplicação não contorna controles do YouTube nem baixa conteúdo por extratores não oficiais. Para processar o vídeo, importe o arquivo original ou outro arquivo que você tenha autorização para utilizar.

## Ainda não implementado
- Validação de execução da transcrição em aparelhos reais e melhoria da precisão/temporização.
- IA para identificar assuntos e selecionar os melhores trechos.
- Legendas sincronizadas com timestamps confiáveis e exportação SRT.
- Reenquadramento vertical com rastreamento de rosto.
- Geração de capas.
- Importação automática de arquivos de fontes que autorizem download direto.

A transcrição local foi adicionada ao MVP 0.7.0, mas ainda depende de validação em aparelho real. Seleção inteligente de melhores trechos e legendas temporizadas continuam em desenvolvimento. Não considerar o aplicativo finalizado.

## Compilação
O GitHub Actions compila o APK debug em push para main ou manualmente.

## Saída
O vídeo exportado é salvo em Movies/ClipMind no diretório externo privado do aplicativo.


## Automatic highlight selection (0.7.0)

The **GERAR CORTES** action now runs local Whisper transcription, scores 30-second candidate windows using speech density, vocabulary diversity, emphasis and optional topic matches, then queues an MP4 export for the selected interval. The separate transcription action still saves a TXT transcript and SRT subtitles. This is a lightweight transcript-based ranking heuristic, not a generative semantic model; output quality must be validated with real videos and devices. YouTube links identify public metadata only: import a video file you own or are authorized to edit.

package org.jsoup
object Jsoup { fun parse(text:String):Document=error("Unexercised HTML parser boundary") }
class Document { fun selectFirst(selector:String):Element?=error("Unexercised HTML parser boundary") }
class Element { fun attr(name:String):String=error("Unexercised HTML parser boundary") }
